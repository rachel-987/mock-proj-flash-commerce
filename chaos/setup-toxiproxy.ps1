param([ValidateSet('postgres','redis')][string]$Target='postgres',[switch]$CreateRedisContainer)
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'toxi-common.ps1')
# Existing PostgreSQL proxy is reused. Redis needs a separately published port.
if ($Target -eq 'redis' -and $CreateRedisContainer) {
    $name='flashcommerce-toxiproxy-redis'
    $names=@(& docker ps -a --format '{{.Names}}');if ($LASTEXITCODE -ne 0) {throw 'Docker unavailable'}
    if ($name -notin $names) {
        & docker run -d --name $name -p '127.0.0.1:8475:8474' -p '127.0.0.1:16379:16379' ghcr.io/shopify/toxiproxy:2.13.0 '-host=0.0.0.0'
        if ($LASTEXITCODE -ne 0) {throw 'Redis proxy container creation failed'}
    } else { & docker start $name | Out-Null;if ($LASTEXITCODE -ne 0) {throw 'Redis proxy start failed'} }
}
$port=ProxyPort $Target
$proxies=$null
for ($i=0;$i -lt 10;$i++) {try {$proxies=Toxi GET '/proxies' $null $port;break} catch {if ($i -eq 9) {throw};Start-Sleep -Seconds 1}}
if (!$proxies.PSObject.Properties[$Target]) {
    $listen='0.0.0.0:15433';$upstream='host.docker.internal:5433'
    if ($Target -eq 'redis') {$listen='0.0.0.0:16379';$upstream='host.docker.internal:6379'}
    Toxi POST '/proxies' @{name=$Target;listen=$listen;upstream=$upstream;enabled=$true} $port | Out-Null
}
CheckProxy $Target | ConvertTo-Json -Depth 8
