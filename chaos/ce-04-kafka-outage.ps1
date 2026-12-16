param(
    [string]$BaseUrl = 'http://127.0.0.1:8080',
    [string]$GatewayUrl = 'http://127.0.0.1:8089'
)
$ErrorActionPreference = 'Stop'
# Run only against isolated local test services.
foreach ($address in @($BaseUrl,$GatewayUrl)) {
    if (([uri]$address).Host -notin @('localhost','127.0.0.1','::1')) { throw 'Local test services only' }
}
$BaseUrl = $BaseUrl.TrimEnd('/')
$GatewayUrl = $GatewayUrl.TrimEnd('/')
$root = Split-Path $PSScriptRoot -Parent
$dir = Join-Path $root ('docs/evidence/chaos/ce-04-' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff'))
New-Item -ItemType Directory -Force $dir | Out-Null
$log = Join-Path $dir 'kafka-outage.txt'
function Log([string]$Message) {
    $line = "$(Get-Date -Format o) | $Message"
    $line | Tee-Object -FilePath $log -Append | Out-Host
}
function Save($Name,$Value) {
    ConvertTo-Json -InputObject $Value -Depth 20 | Set-Content -Encoding UTF8 (Join-Path $dir "$Name.json")
}
function Assert($Condition,[string]$Message) {
    if (!$Condition) { throw "FAIL: $Message" }
    Log "PASS: $Message"
}
function Api($Method,$Path,$Body=$null,$Key='') {
    $p = @{Method=$Method;Uri="$BaseUrl/api/v1/$Path";TimeoutSec=30}
    if ($null -ne $Body) { $p.ContentType='application/json'; $p.Body=ConvertTo-Json -InputObject $Body -Compress }
    if ($Key) { $p.Headers=@{'Idempotency-Key'=$Key} }
    Invoke-RestMethod @p
}
function Mode($Value) {
    Invoke-RestMethod -Method Post -Uri "$GatewayUrl/admin/mode" -ContentType 'application/json' -Body (@{mode=$Value}|ConvertTo-Json -Compress) -TimeoutSec 10 | Out-Null
    Log "Gateway mode requested: $Value"
}
function Stats { Invoke-RestMethod "$GatewayUrl/admin/stats" -TimeoutSec 10 }
# Query only the current fixture. No SQL writes or schema changes.
function Outbox($OrderId) {
    $id=([guid]$OrderId).ToString()
    $sql="SELECT COALESCE(json_agg(row_to_json(e)), '[]'::json) FROM (SELECT id, event_type, destination, status FROM outbox_events WHERE aggregate_id = '$id' AND destination = 'flashcommerce.payment.saga.events.v1') e;"
    $raw = & docker exec product-postgres psql -X -U app -d flashcommerce -v ON_ERROR_STOP=1 -At -c $sql
    if ($LASTEXITCODE -ne 0) { throw 'Read-only outbox query failed' }
    ConvertFrom-Json -InputObject ($raw -join "`n")
}
function State {
    @{order=(Api GET "orders/$($order.id)");inventory=(Api GET "inventories/products/$productId");sale=(Api GET "flash-sales/$($sale.id)");payment=(Api GET "payments/$($payment.id)");outbox=@(Outbox $order.id)}
}
function DockerCommand([string[]]$Arguments) {
    & docker @Arguments | Out-Host
    if ($LASTEXITCODE -ne 0) { throw "Docker command failed: $Arguments" }
}
$exitCode=0
$restoreBroker=$false
$gatewayReachable=$false
try {
    Log 'CE-04: temporary broker outage; requires saga and resilience profiles, dedicated local test environment.'
    $appPid=Get-NetTCPConnection -LocalPort 8080 -State Listen | Select-Object -First 1 -ExpandProperty OwningProcess
    $links=@(Get-NetTCPConnection -RemotePort 9092 -State Established -ErrorAction SilentlyContinue | Where-Object {$_.OwningProcess -eq $appPid})
    Assert ($links.Count -gt 0) 'Application connected to Kafka'
    $running=& docker inspect -f '{{.State.Running}}' flash-commerce-kafka
    Assert ($LASTEXITCODE -eq 0 -and $running -eq 'true') 'Broker container running'
    # Explicitly create the isolated Saga topics before stopping the broker.
    foreach ($topic in @('flashcommerce.payment.saga.events.v1','flashcommerce.payment.saga.events.v1.DLT')) {
        DockerCommand @('exec','flash-commerce-kafka','/opt/kafka/bin/kafka-topics.sh','--bootstrap-server','localhost:9092','--create','--if-not-exists','--topic',$topic,'--partitions','3','--replication-factor','1')
    }
    $initial=Stats; $gatewayReachable=$true; Mode SUCCESS
    Save 'gateway-initial' $initial
    $p=Api POST 'products' @{sku=('CHAOS-'+[guid]::NewGuid().ToString('N'));name='CE-04 fixture';description='Local broker outage test';price=18000000}
    $productId=$p.id
    if ($p.status -ne 'ACTIVE') { Api PATCH "products/$productId/activate" | Out-Null }
    Api POST 'inventories' @{productId=$productId;initialStock=1} | Out-Null
    $start=[DateTime]::UtcNow.AddSeconds(20)
    $sale=Api POST 'flash-sales' @{productId=$productId;name='CE-04 broker outage';salePrice=12000000;totalQuantity=1;maxPerCustomer=1;startAt=$start.ToString('o');endAt=$start.AddMinutes(15).ToString('o')}
    Api PATCH "flash-sales/$($sale.id)/publish" | Out-Null
    $deadline=[DateTime]::UtcNow.AddSeconds(60)
    do { Start-Sleep -Seconds 1; $current=Api GET "flash-sales/$($sale.id)" } until ($current.active -or [DateTime]::UtcNow -gt $deadline)
    Assert $current.active 'Sale active'
    # Stop the broker before creating the order to avoid consuming its short payment window.
    $restoreBroker=$true
    DockerCommand @('stop','flash-commerce-kafka')
    $running=& docker inspect -f '{{.State.Running}}' flash-commerce-kafka
    Assert ($LASTEXITCODE -eq 0 -and $running -eq 'false') 'Broker stopped'
    $customer=[guid]::NewGuid().ToString()
    $order=Api POST 'orders' @{customerId=$customer;flashSaleId=$sale.id;quantity=1} "chaos-$customer"
    Save 'fixture' @{productId=$productId;saleId=$sale.id;orderId=$order.id;appPid=$appPid}
    Assert ($order.status -eq 'PENDING_PAYMENT') 'Order reserved while broker down'
    $before=Stats
    $payment=Api POST 'payments' @{orderId=$order.id}
    Save 'payment' $payment
    Assert ($payment.status -eq 'SUCCEEDED') 'Payment committed while broker down'
    $fault=State; Save 'fault-state' $fault
    Assert ($fault.order.status -eq 'PAYMENT_PROCESSING') 'Order awaits Saga event'
    Assert ($fault.inventory.totalStock -eq 1 -and $fault.inventory.reservedStock -eq 1 -and $fault.sale.reservedQuantity -eq 1 -and $fault.sale.soldQuantity -eq 0) 'Reservation retained during outage'
    Assert ($fault.outbox.Count -eq 1 -and $fault.outbox[0].event_type -eq 'PaymentSucceeded' -and $fault.outbox[0].status -in @('PENDING','PROCESSING')) 'Durable unpublished PaymentSucceeded event'
    # Restore promptly: finite retries are not a guarantee of indefinite recovery.
    DockerCommand @('start','flash-commerce-kafka')
    $restoreBroker=$false
    $deadline=[DateTime]::UtcNow.AddSeconds(120)
    do {
        $final=State
        Log "Recovery | order=$($final.order.status) | outbox=$($final.outbox.status)"
        Save 'latest-recovery-state' $final
        if ($final.outbox.status -eq 'FAILED') { throw 'Outbox retries exhausted; retain evidence for operator inspection' }
        if ($final.order.status -eq 'PAID' -and $final.outbox.status -eq 'PUBLISHED') { break }
        Start-Sleep -Seconds 2
    } while ([DateTime]::UtcNow -lt $deadline)
    Save 'final-state' $final
    Assert ($final.order.status -eq 'PAID') 'Saga completed order'
    Assert ($final.outbox.Count -eq 1 -and $final.outbox[0].status -eq 'PUBLISHED' -and $final.outbox[0].id -eq $fault.outbox[0].id) 'Same outbox event published'
    Assert ($final.payment.status -eq 'SUCCEEDED' -and $final.payment.id -eq $payment.id) 'Payment unchanged'
    Assert ($final.inventory.totalStock -eq 0 -and $final.inventory.reservedStock -eq 0 -and $final.inventory.availableStock -eq 0 -and $final.sale.reservedQuantity -eq 0 -and $final.sale.soldQuantity -eq 1 -and $final.sale.availableQuantity -eq 0) 'Inventory and sale invariants'
    $after=Stats; Save 'gateway-final' $after
    Assert (($after.charges-$before.charges) -eq 1 -and ($after.duplicates-$before.duplicates) -eq 0) 'One charge, no duplicate observed'
    $finalPid=Get-NetTCPConnection -LocalPort 8080 -State Listen | Select-Object -First 1 -ExpandProperty OwningProcess
    Assert ($finalPid -eq $appPid) 'Application PID unchanged'
    Log 'CE-04 PASS: broker outage and Outbox/Saga recovery'
} catch {
    $exitCode=1; Log "CE-04 FAILED: $($_.Exception.Message)"
    if ($_.ErrorDetails.Message) { Log $_.ErrorDetails.Message }
} finally {
    if ($restoreBroker) { try { DockerCommand @('start','flash-commerce-kafka') } catch { $exitCode=1; Log "BROKER RESTORE FAILED: $_" } }
    if ($gatewayReachable) { try { Mode SUCCESS } catch { $exitCode=1; Log "GATEWAY RESTORE FAILED: $_" } }
    Log "Evidence directory: $dir"
    Log 'Fixtures retained; no manual replay or payment retry performed.'
}
exit $exitCode
