param([Parameter(Mandatory=$true)][int]$JavaPid,[ValidateRange(5,600)][int]$Seconds=60,[ValidateSet('baseline','tuned','demo')][string]$Mode='demo')
$ErrorActionPreference='Stop'
$proc=Get-Process -Id $JavaPid
if ($proc.ProcessName -notmatch '^javaw?$') {throw 'PID is not Java'}
$dir=Join-Path (Split-Path -Parent $PSScriptRoot) ('docs/evidence/profiling/'+$Mode+'-'+(Get-Date -Format yyyyMMdd-HHmmss-fff))
New-Item -ItemType Directory -Force $dir | Out-Null
$file=Join-Path $dir 'recording.jfr'
$jcmd='jcmd';if ($env:JAVA_HOME) {$jcmd=Join-Path $env:JAVA_HOME 'bin/jcmd.exe'}
& $jcmd $JavaPid JFR.start "name=fc-$(Get-Date -Format HHmmss)" 'settings=profile' "duration=${Seconds}s" "filename=$file"
if ($LASTEXITCODE -ne 0) {throw 'JFR start failed'}
Write-Host "Recording scheduled by JVM for $Seconds seconds: $file. Run workload in another terminal."
