param([Parameter(Mandatory=$true)][guid]$ProductId,[switch]$ConfirmOutage)
$ErrorActionPreference='Stop'
if (!$ConfirmOutage) {throw 'Use -ConfirmOutage only on isolated local services'}
$running=& docker inspect -f '{{.State.Running}}' flashcommerce-redis
if ($LASTEXITCODE -ne 0 -or $running -ne 'true') {throw 'Redis must be running initially'}
$dir=Join-Path (Split-Path -Parent $PSScriptRoot) ('docs/evidence/chaos/ce-01-'+(Get-Date -Format yyyyMMdd-HHmmss-fff))
New-Item -ItemType Directory -Force $dir | Out-Null
$rows=New-Object 'System.Collections.Generic.List[object]'
function Probe($phase) {
    1..5 | ForEach-Object {
        $sw=[Diagnostics.Stopwatch]::StartNew()
        $r=Invoke-WebRequest -UseBasicParsing "http://127.0.0.1:8080/api/v1/products/$ProductId" -TimeoutSec 30
        $sw.Stop();$body=$r.Content | ConvertFrom-Json
        if ($r.StatusCode -ne 200 -or $body.id -ne $ProductId.ToString()) {throw 'Unexpected product response'}
        $rows.Add([pscustomobject]@{phase=$phase;request=$_;status=$r.StatusCode;elapsedMs=$sw.ElapsedMilliseconds})
    }
}
$owned=$false
try {
    Probe baseline
    $owned=$true; & docker stop flashcommerce-redis | Out-Null
    if ($LASTEXITCODE -ne 0) {throw 'Redis stop failed'}
    Start-Sleep -Seconds 35 # Wait beyond default L1 TTL.
    Probe outage
} finally {
    try {if ($owned) {& docker start flashcommerce-redis | Out-Null;if ($LASTEXITCODE -ne 0) {throw 'RESTORE FAILED'}}}
    finally {$rows | Export-Csv -NoTypeInformation -Encoding UTF8 (Join-Path $dir 'measurements.csv')}
}
Start-Sleep -Seconds 35
try {Probe recovery} finally {$rows | Export-Csv -NoTypeInformation -Encoding UTF8 (Join-Path $dir 'measurements.csv')}
Write-Host "CE-01 PASS: HTTP availability and recovery observed; DB fallback not directly traced. $dir"
