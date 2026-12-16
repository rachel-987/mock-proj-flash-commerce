param(
 [ValidateSet('read','flash')][string]$Mode='read',
 [ValidateRange(1,5000)][int]$Vus=100,
 [string]$Label='baseline',
 [string]$ProductId='',
 [string]$BaseUrl='http://127.0.0.1:8080',
 [ValidateRange(1,5000)][int]$Quota=50
)
$ErrorActionPreference='Stop'
Set-Location (Join-Path $PSScriptRoot '..')
if ($Label -notmatch '^[a-zA-Z0-9_-]+$') { throw 'Invalid label' }
Get-Command k6 -ErrorAction Stop | Out-Null
$dir=Join-Path (Get-Location) "docs/evidence/performance/$Label"
New-Item -ItemType Directory -Force $dir | Out-Null
function Api($Method,$Path,$Body=$null) {
 $p=@{Method=$Method;Uri="$BaseUrl/api/v1/$Path";TimeoutSec=30}
 if ($null -ne $Body) {$p.ContentType='application/json';$p.Body=($Body | ConvertTo-Json -Compress)}
 Invoke-RestMethod @p
}
if ($Mode -eq 'flash' -or !$ProductId) {
 $p=Api POST 'products' @{sku=('PERF-'+[guid]::NewGuid().ToString('N'));name='Performance fixture';description='Local benchmark only';price=18000000}
 $ProductId=$p.id
 if ($p.status -ne 'ACTIVE') {Api PATCH "products/$ProductId/activate" | Out-Null}
}
$env:BASE_URL=$BaseUrl; $env:PRODUCT_ID=$ProductId; $env:VUS="$Vus"
$env:DURATION='60s'
$env:K6_WEB_DASHBOARD='true'; $env:K6_WEB_DASHBOARD_PORT='-1'; $env:K6_WEB_DASHBOARD_PERIOD='1s'
$env:K6_WEB_DASHBOARD_EXPORT=Join-Path $dir "$Mode.html"
$fixture=@{productId=$ProductId;vus=$Vus;mode=$Mode;label=$Label;startedUtc=[DateTime]::UtcNow.ToString('o')}
if ($Mode -eq 'flash') {
 Api POST 'inventories' @{productId=$ProductId;initialStock=$Quota} | Out-Null
 $start=[DateTime]::UtcNow.AddSeconds(20)
 $s=Api POST 'flash-sales' @{productId=$ProductId;name='Performance flash sale';salePrice=12000000;totalQuantity=$Quota;maxPerCustomer=1;startAt=$start.ToString('o');endAt=$start.AddMinutes(15).ToString('o')}
 Api PATCH "flash-sales/$($s.id)/publish" | Out-Null
 $env:SALE_ID=$s.id; $env:RUN_ID=[guid]::NewGuid().ToString().Substring(0,23)
 $fixture.saleId=$s.id; $fixture.quota=$Quota
 $deadline=[DateTime]::UtcNow.AddSeconds(60)
 do {Start-Sleep -Seconds 1; $current=Api GET "flash-sales/$($s.id)"} until ($current.active -or [DateTime]::UtcNow -gt $deadline)
 if (!$current.active) {throw 'Sale not active'}
 $script='flash-sale.js'
} else {
 # Warmup is excluded from measured k6 traffic. Same product may be reused after restart.
 1..100 | ForEach-Object {Api GET "products/$ProductId" | Out-Null}
 $script='product-read.js'
}
$fixture | ConvertTo-Json | Set-Content -Encoding UTF8 (Join-Path $dir "$Mode-fixture.json")
Write-Host "Product ID: $ProductId"
# Preserve k6 stdout and raw time series for independent analysis.

$previousPreference = $ErrorActionPreference

try {
    # Native tools may write non-fatal warnings to stderr.
    $ErrorActionPreference = "Continue"

    # Keep the existing k6 command here.
& k6 run --out "csv=$(Join-Path $dir "$Mode-metrics.csv")" "performance/k6/$script" 2>&1 | Tee-Object -FilePath (Join-Path $dir "$Mode-console.txt")

    $k6ExitCode = $LASTEXITCODE
}
finally {
    $ErrorActionPreference = $previousPreference
}

# Fail only when k6 returns a non-zero exit code.
if ($k6ExitCode -ne 0) {
    throw "k6 execution failed with exit code $k6ExitCode"
}
$code=$LASTEXITCODE
if ($Mode -eq 'flash') {
 $finalSale=Api GET "flash-sales/$($s.id)"
 $inventory=Api GET "inventories/products/$ProductId"
 @{sale=$finalSale;inventory=$inventory} | ConvertTo-Json -Depth 8 | Set-Content -Encoding UTF8 (Join-Path $dir 'flash-final-state.json')
 Write-Host "Final sale reserved=$($finalSale.reservedQuantity), sold=$($finalSale.soldQuantity), available=$($finalSale.availableQuantity)"
 if ($finalSale.reservedQuantity -ne [Math]::Min($Vus,$Quota) -or $finalSale.soldQuantity -ne 0 -or $inventory.reservedStock -ne $finalSale.reservedQuantity -or $inventory.totalStock -ne $Quota -or $inventory.availableStock -ne ($Quota-$finalSale.reservedQuantity)) {throw 'Final reservation invariant failed; inspect evidence'}
}
if ($code -ne 0) {throw "k6 exit code $code; inspect console and evidence"}
