$ErrorActionPreference='Stop'
foreach ($port in @(8080,8089,5433,6379,9092,8474,15433)) {
    if (!(Test-NetConnection 127.0.0.1 -Port $port -InformationLevel Quiet -WarningAction SilentlyContinue)) {throw "Port $port unreachable"}
}
$redis=& docker exec flashcommerce-redis redis-cli ping
if ($LASTEXITCODE -ne 0 -or $redis -ne 'PONG') {throw 'Redis ping failed'}
. (Join-Path $PSScriptRoot 'toxi-common.ps1')
$p=CheckProxy postgres
if (!$p.enabled -or @($p.toxics | Where-Object {$_}).Count) {throw 'Postgres proxy not clean'}
$g=Invoke-RestMethod 'http://127.0.0.1:8089/health' -TimeoutSec 5
if ($g.status -ne 'UP') {throw 'Gateway unhealthy'}
Invoke-RestMethod 'http://127.0.0.1:8080/v3/api-docs' -TimeoutSec 10 | Out-Null
Write-Host 'Recovery connectivity checks PASS. Run smoke test for business invariants; this is not full CE-05 evidence.'
