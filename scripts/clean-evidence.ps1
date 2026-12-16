[CmdletBinding(SupportsShouldProcess=$true)]
param([switch]$Apply,[switch]$Archive,[switch]$IncludeBuild)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
if (!(Test-Path -LiteralPath (Join-Path $root 'pom.xml') -PathType Leaf)) { throw 'Run from the FlashCommerce project.' }
# Only known generated output directories are eligible. Never touch source, Git or Docker.
$paths = @('acceptance/results','docs/evidence','diagnostics/logs','target/surefire-reports','target/failsafe-reports','target/pacts')
if ($IncludeBuild) { $paths = @($paths | Where-Object { $_ -notlike 'target/*' }) + @('target') }
# Reject junctions/symlinks, including ancestors, before traversing or deleting.
function Assert-OrdinaryPath([string]$relative) {
    $current = $root
    foreach ($part in ($relative -split '/')) {
        $current = Join-Path $current $part
        if (Test-Path -LiteralPath $current) {
            $item = Get-Item -LiteralPath $current -Force
            if ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw "Reparse point refused: $current" }
        }
    }
}
function Get-SafeFiles([string]$path) {
    foreach ($item in (Get-ChildItem -LiteralPath $path -Force)) {
        if ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw "Reparse point refused: $($item.FullName)" }
        if ($item.PSIsContainer) { Get-SafeFiles $item.FullName } else { $item }
    }
}
$items = @(); $total = 0
foreach ($relative in $paths) {
    Assert-OrdinaryPath $relative
    $path = Join-Path $root $relative
    if (!(Test-Path -LiteralPath $path)) { continue }
    if (!(Test-Path -LiteralPath $path -PathType Container)) { throw "Expected directory: $path" }
    $files = @(Get-SafeFiles $path)
    $bytes = [long](($files | Measure-Object Length -Sum).Sum)
    $total += $bytes
    $items += [pscustomobject]@{Relative=$relative;Path=$path;Files=$files.Count;MB=[math]::Round($bytes/1MB,2)}
}
$items | Select-Object Relative,Files,MB | Format-Table -AutoSize
Write-Host ('Total: {0:N2} MB' -f ($total/1MB))
if (!$Apply) { Write-Host 'PREVIEW ONLY. Use -Apply to clean, or -Apply -Archive to preserve results outside the repository.'; return }
if (!$items.Count) { Write-Host 'Nothing to clean.'; return }
# Stop all tests and recordings manually first. Port check protects a running local app.
if (Get-NetTCPConnection -LocalPort 8080 -State Listen -ErrorAction SilentlyContinue) { throw 'Stop the local application before cleanup.' }
$backup = Join-Path (Split-Path -Parent $root) ('FlashCommerce-evidence-' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff') + '-' + [guid]::NewGuid().ToString('N').Substring(0,8))
foreach ($item in $items) {
    if ($PSCmdlet.ShouldProcess($item.Path, $(if ($Archive) {'Archive generated output'} else {'Delete generated output'}))) {
        Assert-OrdinaryPath $item.Relative
        if ($Archive) {
            $destination = Join-Path $backup $item.Relative
            New-Item -ItemType Directory -Path (Split-Path -Parent $destination) -Force | Out-Null
            Move-Item -LiteralPath $item.Path -Destination $destination
        } else { Remove-Item -LiteralPath $item.Path -Recurse -Force }
        Write-Host "CLEANED: $($item.Relative)"
    }
}
if ($Archive -and (Test-Path -LiteralPath $backup)) { Write-Host "Archive: $backup" }
Write-Host 'Cleanup finished. Database, containers, source and Git history were not modified.'
