[CmdletBinding()]
param([string]$ResultDirectory='')
. (Join-Path $PSScriptRoot '_common.ps1')
Invoke-AcceptanceStage -Name 'saga' -ResultDirectory $ResultDirectory -Action {
    param($dir)
    # Run real project tests and verify fresh Surefire results.
    $tests = @(
        'PaymentSagaIntegrationTest',
        'PaymentWorkflowIntegrationTest',
        'PaymentServiceIntegrationTest',
        'PaymentOutboxEventAdapterTest',
        'OutboxEventTest',
        'OutboxIntegrationTest',
        'OutboxPublisherServiceTest',
        'OutboxWorkerPersistenceIntegrationTest',
        'OutboxWorkerConcurrencyIntegrationTest',
        'OutboxEndToEndIntegrationTest',
        'KafkaEventPublisherTest',
        'KafkaConsumerReliabilityIntegrationTest',
        'KafkaErrorHandlingIntegrationTest',
        'KafkaMessagingIntegrationTest',
        'KafkaLabEventHandlerTest'
    )
    Invoke-MavenAcceptance -Tests $tests -StageDir $dir
}
