[CmdletBinding()]
param([string]$ResultDirectory='')
. (Join-Path $PSScriptRoot '_common.ps1')
Invoke-AcceptanceStage -Name 'architecture' -ResultDirectory $ResultDirectory -Action {
    param($dir)
    # Run real project tests and verify fresh Surefire results.
    $tests = @(
        'ArchitectureTest'
    )
    Invoke-MavenAcceptance -Tests $tests -StageDir $dir
}
