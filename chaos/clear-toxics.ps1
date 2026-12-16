param([ValidateSet('postgres','redis')][string]$Target='postgres')
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'toxi-common.ps1')
$p=CheckProxy $Target
# Remove only manual demo faults; never delete experiment-owned or unrelated toxics.
foreach ($t in @($p.toxics | Where-Object {$_.name -in @('fc-demo-latency','fc-demo-timeout')})) {
    Toxi DELETE "/proxies/$Target/toxics/$($t.name)" $null (ProxyPort $Target) | Out-Null
}
CheckProxy $Target | ConvertTo-Json -Depth 8
