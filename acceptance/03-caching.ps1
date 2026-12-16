[CmdletBinding()]
param([string]$ResultDirectory='')
. (Join-Path $PSScriptRoot '_common.ps1')
Invoke-AcceptanceStage -Name 'caching' -ResultDirectory $ResultDirectory -Action {
    param($dir)
    # Run real project tests and verify fresh Surefire results.
    $tests = @(
        'CaffeineCacheTest',
        'CaffeineProductCacheAdapterTest',
        'MultiLevelProductCacheAdapterTest',
        'ProductCacheInvalidationListenerTest',
        'RedisCacheInvalidationPublisherTest',
        'RedisCacheInvalidationSubscriberTest',
        'RedisProductCacheAdapterTest',
        'ProductQueryServiceTest',
        'ProductCacheIntegrationTest',
        'MultiLevelProductCacheIntegrationTest',
        'RedisCacheInvalidationIntegrationTest',
        'ProductLoadLockIntegrationTest',
        'SpringCacheIntegrationTest',
        'RedisIntegrationTest'
    )
    Invoke-MavenAcceptance -Tests $tests -StageDir $dir
}
