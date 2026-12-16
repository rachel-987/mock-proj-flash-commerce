[CmdletBinding()]
param([string]$ResultDirectory='')
. (Join-Path $PSScriptRoot '_common.ps1')
Invoke-AcceptanceStage -Name 'resilience' -ResultDirectory $ResultDirectory -Action {
    param($dir)
    # Run real project tests and verify fresh Surefire results.
    $tests = @(
        'PaymentGatewayResiliencePolicyTest',
        'ResilientPaymentGatewayTest',
        'HttpPaymentGatewayAdapterTest'
    )
    Invoke-MavenAcceptance -Tests $tests -StageDir $dir
}
