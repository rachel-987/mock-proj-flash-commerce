param([Parameter(Mandatory=$true)][string]$Recording)
$ErrorActionPreference='Stop'
$file=(Resolve-Path -LiteralPath $Recording).Path
$jfr='jfr';if ($env:JAVA_HOME) {$jfr=Join-Path $env:JAVA_HOME 'bin/jfr.exe'}
$dir=Split-Path -Parent $file
& $jfr summary $file | Set-Content -Encoding UTF8 (Join-Path $dir 'jfr-summary.txt')
if ($LASTEXITCODE -ne 0) {throw 'JFR summary failed'}
& $jfr print --events 'jdk.GarbageCollection,jdk.GCPhasePause,jdk.CPULoad' $file | Set-Content -Encoding UTF8 (Join-Path $dir 'jfr-gc-cpu.txt')
if ($LASTEXITCODE -ne 0) {throw 'JFR event export failed'}
Write-Host 'Summary and selected GC/CPU events exported. No flame graph or leak conclusion generated.'
