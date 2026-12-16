[CmdletBinding()]
param([string]$ResultDirectory='')
. (Join-Path $PSScriptRoot '_common.ps1')
Invoke-AcceptanceStage -Name 'locking' -ResultDirectory $ResultDirectory -Action {
    param($dir)
    # Run real project tests and verify fresh Surefire results.
    $tests = @(
        'InventoryTest',
        'InventoryServiceTest',
        'InventoryConcurrencyTest',
        'FlashSaleTest',
        'FlashSaleServiceTest',
        'OrderTest',
        'OrderServiceTest',
        'OrderIntegrationTest',
        'PaymentPersistenceIntegrationTest'
    )
    Invoke-MavenAcceptance -Tests $tests -StageDir $dir
}
