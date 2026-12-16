[CmdletBinding()]
param(
    [ValidateSet('baseline','tuned','demo')][string]$Mode='demo',
    [ValidateRange(1,5000)][int]$Vus=100,
    [ValidateRange(5,120)][int]$Seconds=60,
    [int]$JavaPid=0,
    [guid]$ProductId=[guid]::Empty,
    [switch]$ConfirmLocalWrite,[switch]$KeepRecording,
    [string]$ResultDirectory=''
)
. (Join-Path $PSScriptRoot '_common.ps1')
Invoke-AcceptanceStage -Name ('profiling-' + $Mode) -ResultDirectory $ResultDirectory -Action {
    param($dir)
    if (!$ConfirmLocalWrite) {throw 'Use -ConfirmLocalWrite only for a local benchmark; a product fixture may be created.'}
    Assert-LocalApp
    Get-Command k6 -ErrorAction Stop | Out-Null
    $appId=Get-NetTCPConnection -LocalPort 8080 -State Listen | Select-Object -First 1 -ExpandProperty OwningProcess
    if ($JavaPid -gt 0 -and $JavaPid -ne $appId) {throw 'JavaPid must be the local app listening on port 8080.'}
    $proc=Get-Process -Id $appId
    if ($proc.ProcessName -notmatch '^javaw?$') {throw 'Application process is not Java.'}
    $jcmd='jcmd'; if ($env:JAVA_HOME) {$jcmd=Join-Path $env:JAVA_HOME 'bin/jcmd.exe'}
    $jfr='jfr'; if ($env:JAVA_HOME) {$jfr=Join-Path $env:JAVA_HOME 'bin/jfr.exe'}
    Get-Command $jcmd -ErrorAction Stop | Out-Null
    Get-Command $jfr -ErrorAction Stop | Out-Null
    $id=$ProductId
    if ($id -eq [guid]::Empty) {$id=New-ProductFixture 'PROFILE'}
    $name='fc-'+[guid]::NewGuid().ToString('N').Substring(0,12)
    $recording=Join-Path $dir 'recording.jfr'
    Invoke-NativeLogged $jcmd @("$appId",'VM.flags') (Join-Path $dir 'jvm-flags.txt')
    # Record the actual workload, with a bounded recording even if this shell is interrupted.
    Invoke-NativeLogged $jcmd @("$appId",'JFR.start',"name=$name",'settings=profile','duration=300s','maxsize=64m',"filename=$recording") (Join-Path $dir 'jfr-start.txt')
    try {
        Invoke-ChildScript 'performance/run-load.ps1' @('-Mode','read','-Vus',"$Vus",'-Duration',"${Seconds}s",'-ProductId',$id.ToString(),'-Label',$Mode,'-OutputDirectory',(Join-Path $dir 'workload')) (Join-Path $dir 'workload.txt')
    } finally {
        Invoke-NativeLogged $jcmd @("$appId",'JFR.stop',"name=$name", "filename=$recording") (Join-Path $dir 'jfr-stop.txt')
    }
    if (!(Test-Path -LiteralPath $recording) -or (Get-Item -LiteralPath $recording).Length -le 0) {throw 'JFR recording is missing or empty.'}
    Invoke-ChildScript 'profiling/analyze-profile.ps1' @('-Recording',$recording) (Join-Path $dir 'analysis.txt')
    foreach ($f in @('jfr-summary.txt','jfr-gc-cpu.txt')) {if (!(Test-Path -LiteralPath (Join-Path $dir $f))) {throw "Missing profiling result: $f"}}
    $java='java'; if ($env:JAVA_HOME) {$java=Join-Path $env:JAVA_HOME 'bin/java.exe'}
    # Generate graphs without storing folded stack files or external Python libraries.
    Invoke-NativeLogged $java @((Join-Path $script:ProjectRoot 'profiling/FlameGraphs.java'),$recording,$dir) (Join-Path $dir 'flamegraphs.txt')
    foreach ($f in @('cpu-flame.svg','allocation-flame.svg')) {if (!(Test-Path -LiteralPath (Join-Path $dir $f))) {throw "Missing flame graph: $f"}}
    if (!$KeepRecording) {Remove-Item -LiteralPath $recording -Force}
    Write-Host 'Profiling PASS means recording and export succeeded. No performance improvement or memory leak conclusion is asserted.'
    Write-Host 'Compare baseline/tuned on separate JVM runs with identical VUs, duration and product ID.'
}
