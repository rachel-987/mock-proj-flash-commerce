[CmdletBinding()]
param([string]$ResultDirectory='')
. (Join-Path $PSScriptRoot '_common.ps1')
Invoke-AcceptanceStage -Name 'contract' -ResultDirectory $ResultDirectory -Action {
    param($dir)
    Assert-TestEnvironment
    $start = [DateTime]::UtcNow
    Invoke-ChildScript 'scripts/run-pact.ps1' @() (Join-Path $dir 'pact.txt')
    Assert-SurefireResults -StartedUtc $start -Expected @('PaymentGatewayConsumerPactTest','PaymentGatewayProviderPactIT') -OutputFile (Join-Path $dir 'test-counts.json')
    $pact = Join-Path $script:ProjectRoot 'target/pacts/FlashCommerce-MockPaymentGateway.json'
    if (!(Test-Path -LiteralPath $pact)) { throw 'Expected Pact JSON missing.' }
    Copy-Item -LiteralPath $pact -Destination $dir
}
