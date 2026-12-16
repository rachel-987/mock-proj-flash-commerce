[CmdletBinding()]
param(
    [ValidateSet('flash','read')][string]$Mode='flash',
    [ValidateRange(1,5000)][int[]]$Vus=@(),
    [ValidateRange(1,5000)][int]$Quota=50,
    [ValidatePattern('^[1-9][0-9]*s$')][string]$Duration='60s',
    [guid]$ProductId=[guid]::Empty,
    [switch]$ConfirmLocalWrite,[switch]$RawCsv,[switch]$Dashboard,
    [string]$ResultDirectory=''
)
. (Join-Path $PSScriptRoot '_common.ps1')
Invoke-AcceptanceStage -Name 'performance' -ResultDirectory $ResultDirectory -Action {
    param($dir)
    if (!$ConfirmLocalWrite) {throw 'Use -ConfirmLocalWrite only on the isolated local benchmark application. Fixtures are retained.'}
    Assert-LocalApp
    Get-Command k6 -ErrorAction Stop | Out-Null
    # Existing performance/start-app.ps1 disables expiration/background work.
    # Require that profile for flash: reservations must not expire during verification.
    if ($Mode -eq 'flash') {
        $appId=Get-NetTCPConnection -LocalPort 8080 -State Listen | Select-Object -First 1 -ExpandProperty OwningProcess
        $app=Get-CimInstance Win32_Process -Filter "ProcessId=$appId"
        if ($app.CommandLine -notmatch '--app\.scheduling\.enabled=false(\s|"|$)') {throw 'Start the local benchmark app via performance/start-app.ps1 (scheduling disabled).'}
    }
    $counts=$Vus
    if (!$counts.Count) {$counts=if ($Mode -eq 'flash') {@(1000,5000)} else {@(100)}}
    $i=0
    foreach ($n in $counts) {
        $i++; $label="$Mode-$n-$i"
        $a=@('-Mode',$Mode,'-Vus',"$n",'-Quota',"$Quota",'-Duration',$Duration,'-Label',$label,'-OutputDirectory',(Join-Path $dir $label))
        if ($ProductId -ne [guid]::Empty -and $Mode -eq 'read') {$a+=@('-ProductId',$ProductId.ToString())}
        if ($RawCsv) {$a+='-RawCsv'}
        if ($Dashboard) {$a+='-Dashboard'}
        Invoke-ChildScript 'performance/run-load.ps1' $a (Join-Path $dir "$label.txt")
    }
    Write-Host 'PASS applies to the executed k6 thresholds and final reservation invariants; not a production SLA.'
}
