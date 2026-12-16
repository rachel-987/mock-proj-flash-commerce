param([ValidateSet('postgres','redis')][string]$Target='postgres',[ValidateRange(1,10000)][int]$Milliseconds=500)
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'toxi-common.ps1')
AddDemoToxic $Target 'fc-demo-latency' 'latency' @{latency=$Milliseconds;jitter=0}
