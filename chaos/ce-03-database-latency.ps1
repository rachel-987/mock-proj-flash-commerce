param(
    [string]$BaseUrl = 'http://127.0.0.1:8080',
    [string]$ToxiUrl = 'http://127.0.0.1:8474',
    [string]$ProductId = '0c9fb4b1-9dd0-4259-aaed-d1365d638097'
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$dir = Join-Path $root ('docs/evidence/chaos/ce-03-' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff'))
New-Item -ItemType Directory -Force $dir | Out-Null
$log = Join-Path $dir 'database-latency.txt'
$rows = New-Object 'System.Collections.Generic.List[object]'
$owned = $false
$toxic = 'ce03-latency-' + [guid]::NewGuid().ToString('N')
function Log($message) {
    $line = "$(Get-Date -Format o) | $message"
    Add-Content -Path $log -Value $line -Encoding UTF8
    Write-Host $line
}
function Toxi($method, $path, $body=$null) {
    $p = @{Method=$method; Uri="$ToxiUrl$path"; UserAgent='FlashCommerce-Chaos-Test/1.0'; TimeoutSec=30; ErrorAction='Stop'}
    if ($null -ne $body) { $p.ContentType='application/json'; $p.Body=($body | ConvertTo-Json -Depth 6 -Compress) }
    Invoke-RestMethod @p
}
function Save($name,$obj) { $obj | ConvertTo-Json -Depth 10 | Set-Content -Encoding UTF8 (Join-Path $dir $name) }
function Probe($phase,$index,$timeout=45) {
    $sw=[Diagnostics.Stopwatch]::StartNew(); $status=0; $body=$null; $errorText=''
    try {
        $r=Invoke-WebRequest -Uri "$BaseUrl/api/v1/inventories/products/$ProductId" -UseBasicParsing -TimeoutSec $timeout -ErrorAction Stop
        $status=[int]$r.StatusCode; $body=$r.Content | ConvertFrom-Json
    } catch {
        $errorText=$_.Exception.Message
        if ($_.Exception.Response) { $status=[int]$_.Exception.Response.StatusCode }
    } finally { $sw.Stop() }
    $valid=($status -eq 200 -and $null -ne $body -and $body.productId -eq $ProductId -and $body.totalStock -eq 5 -and $body.reservedStock -eq 5 -and $body.availableStock -eq 0)
    $row=[pscustomobject]@{phase=$phase;request=$index;httpStatus=$status;elapsedMs=$sw.ElapsedMilliseconds;inventoryValid=$valid;error=$errorText}
    $rows.Add($row)
    Log "$phase #$index | HTTP $status | $($row.elapsedMs) ms | inventoryValid=$valid | $errorText"
    if ($body) { Save "$phase-$index.json" $body }
    if ($status -eq 200 -and !$valid) { throw 'Inventory invariant violated' }
    return $row
}
function EnableProxy($enabled) { Toxi POST '/proxies/postgres' @{enabled=$enabled} | Out-Null }
function RemoveLatency { Toxi DELETE "/proxies/postgres/toxics/$toxic" | Out-Null }
function AddLatency($ms) {
    Toxi POST '/proxies/postgres/toxics' @{name=$toxic;type='latency';stream='downstream';toxicity=1.0;attributes=@{latency=$ms;jitter=0}} | Out-Null
    Save "proxy-latency-$ms.json" (Toxi GET '/proxies/postgres')
}
$passed=$false; $cleanupOk=$true
try {
    # Refuse to alter a proxy that already has faults or is disabled.
    $proxy=Toxi GET '/proxies/postgres'; Save 'proxy-initial.json' $proxy
    if (!$proxy.enabled -or @($proxy.toxics).Count -ne 0 -or $proxy.upstream -ne 'host.docker.internal:5433' -or $proxy.listen -notmatch ':15433$') { throw 'Unexpected proxy configuration; no faults injected' }
    $appPid=Get-NetTCPConnection -LocalPort 8080 -State Listen | Select-Object -First 1 -ExpandProperty OwningProcess
    $connections=@(Get-NetTCPConnection -RemotePort 15433 -State Established -ErrorAction SilentlyContinue | Where-Object {$_.OwningProcess -eq $appPid})
    if ($connections.Count -eq 0) { throw 'Application has no established connections through proxy' }
    Log "Preflight: $($connections.Count) application connections through proxy"
    $owned=$true
    1..3 | ForEach-Object { $r=Probe 'baseline' $_; if (!$r.inventoryValid) {throw 'Baseline failed'} }
    foreach ($ms in @(500,2000)) {
        AddLatency $ms
        try {
            1..3 | ForEach-Object { $r=Probe "latency-$ms" $_ }
        } finally { RemoveLatency }
    }
    # Disconnect only the dedicated proxy, not PostgreSQL itself.
    EnableProxy $false
    Save 'proxy-disabled.json' (Toxi GET '/proxies/postgres')
    try {
        $r=Probe 'disconnected' 1 45
        if ($r.httpStatus -eq 200) { throw 'Unexpected successful read while proxy disabled' }
        if ($r.httpStatus -ne 0 -and $r.httpStatus -lt 500) { throw 'Unexpected HTTP status during database interruption' }
    } finally { EnableProxy $true }
    $recovered=$false
    for ($i=1;$i -le 6;$i++) {
        $r=Probe 'recovery' $i 45
        if ($r.inventoryValid) { $recovered=$true; break }
        Start-Sleep -Seconds 2
    }
    if (!$recovered) {throw 'Database API did not recover within bounded attempts'}
    1..2 | ForEach-Object { $r=Probe 'recovery-confirm' $_; if (!$r.inventoryValid) {throw 'Recovery confirmation failed'} }
    $base=($rows | Where-Object {$_.phase -eq 'baseline'} | Measure-Object elapsedMs -Average).Average
    $moderate=@($rows | Where-Object {$_.phase -eq 'latency-500' -and $_.inventoryValid})
    if ($moderate.Count -ne 3) {throw 'Moderate latency requests did not all succeed'}
    $avg=($moderate | Measure-Object elapsedMs -Average).Average
    if ($avg -lt ($base+250)) {throw 'Expected latency increase not observed'}
    Log 'PASS: Moderate latency observed, interruption detected, and inventory recovered without application restart'
    $passed=$true
} catch { Log "CE-03 FAILED: $($_.Exception.Message)" }
finally {
    if ($owned) {
        try {
            $p=Toxi GET '/proxies/postgres'
            if (@($p.toxics | Where-Object {$_.name -eq $toxic}).Count -gt 0) {RemoveLatency}
            if (!$p.enabled) {EnableProxy $true}
            $p=Toxi GET '/proxies/postgres'; Save 'proxy-final.json' $p
            if (!$p.enabled -or @($p.toxics).Count -ne 0) {throw 'Proxy not restored to clean state'}
        } catch { $cleanupOk=$false; Log "CLEANUP FAILED: $($_.Exception.Message)" }
    }
    $rows | Export-Csv -NoTypeInformation -Encoding UTF8 (Join-Path $dir 'measurements.csv')
    Log "Evidence directory: $dir"
}
if (!$passed -or !$cleanupOk) {exit 1}
Log 'CE-03 PASS (read-only black-box experiment)'
