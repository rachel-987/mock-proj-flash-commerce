param([ValidateRange(0,30000)][int]$Milliseconds=0)
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'toxi-common.ps1')
# Zero blocks downstream traffic until the toxic is removed; client timeout is independent.
AddDemoToxic redis 'fc-demo-timeout' 'timeout' @{timeout=$Milliseconds}
