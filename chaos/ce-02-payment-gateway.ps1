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
$dir = Join-Path $root ('docs/evidence/chaos/ce-02-' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff'))
New-Item -ItemType Directory -Force $dir | Out-Null
$log = Join-Path $dir 'payment-gateway.txt'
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
function Pay($Order,$Index) {
    $sw=[Diagnostics.Stopwatch]::StartNew()
    $p=Api POST 'payments' @{orderId=$Order.id}
    $sw.Stop()
    Save "payment-$Index" $p
    Log "Payment $Index | order=$($Order.id) | payment=$($p.id) | status=$($p.status) | elapsed=$($sw.ElapsedMilliseconds) ms"
    Assert ($null -ne $p.id) "Payment $Index returned an ID"
    return $p
}
$exitCode=0
$gatewayReachable=$false
try {
    Log 'CE-02 started. Requires a fresh resilience-enabled app with synchronous order completion (Saga disabled).'
    $initial=Stats
    $gatewayReachable=$true
    Save 'gateway-initial' $initial
    Mode SUCCESS
    # Seven unique customers share one isolated sale; no existing orders are reused.
    $p=Api POST 'products' @{sku=('CHAOS-'+[guid]::NewGuid().ToString('N'));name='CE-02 fixture';description='Local chaos test only';price=18000000}
    $productId=$p.id
    Assert ([bool]$productId) 'Product created'
    if ($p.status -ne 'ACTIVE') { Api PATCH "products/$productId/activate" | Out-Null }
    Api POST 'inventories' @{productId=$productId;initialStock=7} | Out-Null
    $start=[DateTime]::UtcNow.AddSeconds(20)
    $sale=Api POST 'flash-sales' @{productId=$productId;name='CE-02 payment failure';salePrice=12000000;totalQuantity=7;maxPerCustomer=1;startAt=$start.ToString('o');endAt=$start.AddMinutes(15).ToString('o')}
    Api PATCH "flash-sales/$($sale.id)/publish" | Out-Null
    Save 'fixture' @{productId=$productId;saleId=$sale.id;quota=7}
    $deadline=[DateTime]::UtcNow.AddSeconds(60)
    do { Start-Sleep -Seconds 1; $current=Api GET "flash-sales/$($sale.id)" } until ($current.active -or [DateTime]::UtcNow -gt $deadline)
    Assert $current.active 'Sale active'
    $orders=@(1..7 | ForEach-Object {
        $customer=[guid]::NewGuid().ToString()
        $o=Api POST 'orders' @{customerId=$customer;flashSaleId=$sale.id;quantity=1} "chaos-$customer"
        if (!$o.id) { throw 'Order ID missing' }
        $o
    })
    Save 'orders' $orders
    $beforeSale=Api GET "flash-sales/$($sale.id)"
    $beforeInventory=Api GET "inventories/products/$productId"
    Save 'before-state' @{sale=$beforeSale;inventory=$beforeInventory}
    Assert ($beforeSale.reservedQuantity -eq 7 -and $beforeSale.soldQuantity -eq 0 -and $beforeInventory.reservedStock -eq 7) 'Seven reservations before fault'
    Mode UNAVAILABLE
    $before=Stats
    Save 'gateway-before-fault' $before
    $payments=@()
    foreach ($i in 1..4) {
        $payment=Pay $orders[($i-1)] $i
        $payments += $payment
        Assert ($payment.status -eq 'UNKNOWN') "Payment $i UNKNOWN"
    }
    $afterFour=Stats
    Save 'gateway-after-four' $afterFour
    Assert (($afterFour.requests-$before.requests) -eq 4) 'Four real gateway requests'
    $payment=Pay $orders[4] 5
    $payments += $payment
    $afterFive=Stats
    Save 'gateway-after-five' $afterFive
    Assert ($payment.status -eq 'UNKNOWN') 'Fifth payment UNKNOWN'
    Assert (($afterFive.requests-$afterFour.requests) -eq 0) 'Fifth payment blocked before gateway'
    Assert (($afterFive.charges-$before.charges) -eq 0) 'No charge recorded during failure'
    $faultSale=Api GET "flash-sales/$($sale.id)"
    $faultInventory=Api GET "inventories/products/$productId"
    Save 'fault-state' @{sale=$faultSale;inventory=$faultInventory}
    Assert ($faultSale.reservedQuantity -eq 7 -and $faultSale.soldQuantity -eq 0 -and $faultInventory.reservedStock -eq 7) 'UNKNOWN payments preserve reservations'
    Mode SUCCESS
    Start-Sleep -Seconds 11
    $recoveryBefore=Stats
    foreach ($i in 6..7) {
        $payment=Pay $orders[($i-1)] $i
        $payments += $payment
        Assert ($payment.status -eq 'SUCCEEDED') "Recovery payment $i SUCCEEDED"
    }
    $recoveryAfter=Stats
    Save 'gateway-after-recovery' $recoveryAfter
    Assert (($recoveryAfter.requests-$recoveryBefore.requests) -eq 2) 'Two recovery calls reached gateway'
    Assert (($recoveryAfter.charges-$recoveryBefore.charges) -eq 2) 'Exactly two recovery charges'
    Assert (($recoveryAfter.duplicates-$before.duplicates) -eq 0) 'No duplicate charges observed'
    $finalSale=Api GET "flash-sales/$($sale.id)"
    $finalInventory=Api GET "inventories/products/$productId"
    $finalPayments=@($payments | ForEach-Object { Api GET "payments/$($_.id)" })
    Save 'final-state' @{sale=$finalSale;inventory=$finalInventory;payments=$finalPayments}
    Assert (@($finalPayments | Where-Object {$_.status -eq 'UNKNOWN'}).Count -eq 5) 'Five uncertain payments retained'
    Assert (@($finalPayments | Where-Object {$_.status -eq 'SUCCEEDED'}).Count -eq 2) 'Two successful payments retained'
    Assert ($finalSale.reservedQuantity -eq 5 -and $finalSale.soldQuantity -eq 2 -and $finalSale.availableQuantity -eq 0) 'Sale quota invariant: 5 reserved + 2 sold = 7'
    Assert ($finalInventory.reservedStock -eq 5 -and $finalInventory.availableStock -eq 0) 'Inventory reservation invariant'
    Log 'CE-02 PASS (black-box behavior). Confirm explicit Circuit Breaker state transitions from application logs if available.'
} catch {
    $exitCode=1
    Log "CE-02 FAILED: $($_.Exception.Message)"
    if ($_.ErrorDetails.Message) { Log "HTTP details: $($_.ErrorDetails.Message)" }
} finally {
    if ($gatewayReachable) {
        try { Mode SUCCESS; Save 'gateway-final' (Stats) } catch { $exitCode=1; Log "RESTORE FAILED: $($_.Exception.Message)" }
    }
    Log "Evidence directory: $dir"
    Log 'Test fixtures retained for inspection. UNKNOWN payments are not retried or cancelled automatically.'
}
exit $exitCode
