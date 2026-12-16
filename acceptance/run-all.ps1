[CmdletBinding()]
param([ValidateSet('Quick','Full')][string]$Mode='Quick')
. (Join-Path $PSScriptRoot '_common.ps1')
$run = New-RunDirectory
$plan = [ordered]@{'environment'='00-check-environment.ps1'}
if ($Mode -eq 'Quick') {
    $plan['architecture']='01-architecture.ps1'; $plan['locking']='02-locking.ps1'; $plan['caching']='03-caching.ps1'
    $plan['saga']='04-saga.ps1'; $plan['resilience']='05-resilience.ps1'
} else { $plan['full-regression']='' }
$plan['contract']='06-contract.ps1'
$rows=@(); $blocked=$false
foreach ($entry in $plan.GetEnumerator()) {
    $name=$entry.Key
    if ($blocked) { $rows += [pscustomobject]@{stage=$name;status='NOT_RUN';seconds=0;message='Environment check failed.'}; continue }
    $ok=$true; $message=''
    try {
        if ($name -eq 'full-regression') {
            Invoke-AcceptanceStage -Name $name -ResultDirectory $run -Action { param($dir) Invoke-MavenAcceptance -StageDir $dir -Full }
        } else {
            Invoke-ChildScript ('acceptance/' + $entry.Value) @('-ResultDirectory',$run)
        }
    } catch { $ok=$false; $message=$_.Exception.Message }
    $result=Join-Path (Join-Path $run $name) 'stage-result.json'
    if (Test-Path -LiteralPath $result) {
        $row=Get-Content -LiteralPath $result -Raw | ConvertFrom-Json
        if (!$ok) { $row.status='FAIL'; if (!$row.message) {$row.message=$message} }
        if ($row.status -ne 'PASS') {$ok=$false}
    } else { $ok=$false; $row=[pscustomobject]@{stage=$name;status='FAIL';seconds=0;message="Missing stage result. $message"} }
    $rows += $row
    if ($name -eq 'environment' -and !$ok) {$blocked=$true}
}
$overall=if (@($rows | Where-Object {$_.status -ne 'PASS'}).Count -eq 0 -and $rows.Count -eq $plan.Count) {'PASS'} else {'FAIL'}
[ordered]@{mode=$Mode;overall=$overall;generatedUtc=[DateTime]::UtcNow.ToString('o');stages=@($rows);notRun=@('performance','chaos','profiling','smoke','OpenAPI export')} | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath (Join-Path $run 'acceptance-summary.json') -Encoding UTF8
@('# FlashCommerce acceptance',"Mode: $Mode","Overall (planned Maven/Pact stages only): $overall",'','| Stage | Result | Seconds |','|---|---|---:|') + @($rows | ForEach-Object {"| $($_.stage) | $($_.status) | $($_.seconds) |"}) + @('','Not run: performance, chaos, profiling, smoke and OpenAPI export. Run these separately with their local runtime prerequisites.') | Set-Content -LiteralPath (Join-Path $run 'acceptance-summary.md') -Encoding UTF8
$rows | Select-Object stage,status,seconds | Format-Table -AutoSize | Out-Host
Write-Host "Overall: $overall. Report: $run"
if ($overall -ne 'PASS') {exit 1}
exit 0
