param([switch]$ConfirmLocalWrite)
$ErrorActionPreference='Stop'
if (!$ConfirmLocalWrite) {throw 'Use -ConfirmLocalWrite on an isolated local demo database; fixtures are retained.'}
$base='http://127.0.0.1:8080/api/v1'; $gateway='http://127.0.0.1:8089'
function Api($method,$path,$body=$null,$key='') {
    $p=@{Method=$method;Uri="$base/$path";TimeoutSec=30}
    if ($null -ne $body) {$p.ContentType='application/json';$p.Body=ConvertTo-Json -InputObject $body -Compress}
    if ($key) {$p.Headers=@{'Idempotency-Key'=$key}}
    Invoke-RestMethod @p
}
function Assert($ok,$message) {if (!$ok) {throw "FAIL: $message"};Write-Host "PASS: $message"}
$before=Invoke-RestMethod "$gateway/admin/stats" -TimeoutSec 5
Assert ($before.mode -eq 'SUCCESS') 'Gateway in SUCCESS mode (no mode change performed)'
$id=[guid]::NewGuid().ToString('N')
$dir=Join-Path (Split-Path -Parent $PSScriptRoot) "docs/evidence/smoke/$id"
New-Item -ItemType Directory -Force $dir | Out-Null
function Save($name,$obj) {ConvertTo-Json -InputObject $obj -Depth 12 | Set-Content -Encoding UTF8 (Join-Path $dir "$name.json")}
$p=Api POST 'products' @{sku="SMOKE-$id";name='Smoke fixture';description='Local smoke test';price=18000000}
Save product $p
if ($p.status -ne 'ACTIVE') {Api PATCH "products/$($p.id)/activate" | Out-Null}
Api POST 'inventories' @{productId=$p.id;initialStock=1} | Out-Null
$start=[DateTime]::UtcNow.AddSeconds(10)
$s=Api POST 'flash-sales' @{productId=$p.id;name='Smoke sale';salePrice=12000000;totalQuantity=1;maxPerCustomer=1;startAt=$start.ToString('o');endAt=$start.AddMinutes(15).ToString('o')}
Save sale $s
Api PATCH "flash-sales/$($s.id)/publish" | Out-Null
$deadline=[DateTime]::UtcNow.AddSeconds(60)
do {Start-Sleep -Seconds 1;$current=Api GET "flash-sales/$($s.id)"} until ($current.active -or [DateTime]::UtcNow -ge $deadline)
Assert $current.active 'Sale active'
$body=@{customerId=[guid]::NewGuid().ToString();flashSaleId=$s.id;quantity=1}
$o=Api POST 'orders' $body "smoke-$id"; Save order $o
Assert ($o.status -eq 'PENDING_PAYMENT') 'Order reserved'
$dup=Api POST 'orders' $body "smoke-$id"
Assert ($dup.id -eq $o.id) 'Order idempotency'
$pay=Api POST 'payments' @{orderId=$o.id}; Save payment $pay
Assert ($pay.status -eq 'SUCCEEDED') 'Payment succeeded (no automatic retry)'
$deadline=[DateTime]::UtcNow.AddSeconds(60)
do {$final=Api GET "orders/$($o.id)";if ($final.status -eq 'PAID') {break};Start-Sleep -Seconds 1} while ([DateTime]::UtcNow -lt $deadline)
Save final-order $final
Assert ($final.status -eq 'PAID') 'Order paid'
$i=Api GET "inventories/products/$($p.id)"; $sale=Api GET "flash-sales/$($s.id)"
Save inventory $i; Save final-sale $sale
Assert ($i.totalStock -eq 0 -and $i.reservedStock -eq 0 -and $i.availableStock -eq 0 -and $sale.soldQuantity -eq 1 -and $sale.reservedQuantity -eq 0) 'Inventory and sale invariants'
$after=Invoke-RestMethod "$gateway/admin/stats" -TimeoutSec 5
Save gateway-before $before;Save gateway-after $after
Assert (($after.charges-$before.charges) -eq 1 -and ($after.duplicates-$before.duplicates) -eq 0) 'One charge in isolated environment'
Write-Host "SMOKE PASS: $dir (fixtures retained; PAID alone does not prove asynchronous delivery)"
