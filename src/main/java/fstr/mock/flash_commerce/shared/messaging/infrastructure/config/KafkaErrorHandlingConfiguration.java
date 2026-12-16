package fstr.mock.flash_commerce.shared.messaging.infrastructure.config;

import fstr.mock.flash_commerce.shared.messaging.exception.InvalidEventException;

import org.apache.kafka.common.TopicPartition;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import org.springframework.kafka.core.KafkaTemplate;

import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;

import org.springframework.util.backoff.FixedBackOff;

import java.time.Duration;

/**
 * Centralized error handling policy for Kafka record listeners.
 * <p>
 * The policy separates temporary failures from invalid events
 * and prevents poison messages from blocking consumers forever.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "app.messaging.kafka.enabled", havingValue = "true")
public class KafkaErrorHandlingConfiguration {

    private static final Logger log = LoggerFactory.getLogger(KafkaErrorHandlingConfiguration.class);

    /**
     * Dead-letter recovery preserves failed records for
     * troubleshooting, reconciliation and controlled replay.
     */
    @Bean
    public DeadLetterPublishingRecoverer deadLetterPublishingRecoverer(KafkaTemplate<String, String> kafkaTemplate) {

        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(
                kafkaTemplate,
                (record, exception) -> {

                    // Preserve the source partition.
                    // The DLT must have at least as many
                    // partitions as the original topic.
                    String deadLetterTopic = record.topic() + ".DLT";

                    return new TopicPartition(deadLetterTopic, record.partition());
                });

        // Recovery must fail if the DLT publication fails.
        // Otherwise, the source offset could advance even
        // though the failed record was not safely recovered.
        recoverer.setFailIfSendResultIsError(true);

        // Configure the minimum wait for send-result verification.
        // The effective wait may also depend on producer
        // delivery.timeout.ms and the recoverer's timeout buffer.
        recoverer.setWaitForSendResultTimeout(Duration.ofSeconds(40));

        return recoverer;
    }

    /**
     * Configure blocking retries and dead-letter recovery.
     */
    @Bean
    public DefaultErrorHandler kafkaErrorHandler(DeadLetterPublishingRecoverer recoverer) {

        // Two retries after the initial attempt:
        //
        // Attempt 1
        // Wait 1000 ms
        // Attempt 2
        // Wait 1000 ms
        // Attempt 3
        // Recover to DLT if processing still fails.
        FixedBackOff backOff = new FixedBackOff(1000L, 2L);

        DefaultErrorHandler errorHandler = new DefaultErrorHandler(recoverer, backOff);

        // Invalid event content cannot be repaired by retrying.
        // Send it directly to the DLT after the first failure.
        errorHandler.addNotRetryableExceptions(InvalidEventException.class);

        // MANUAL_IMMEDIATE is configured on the listener.
        // Commit the recovered record's offset only after
        // successful dead-letter recovery.
        errorHandler.setCommitRecovered(true);

        // Do not treat a handled error as a normal listener
        // acknowledgment. Recovered offsets are handled
        // explicitly through commitRecovered.
        errorHandler.setAckAfterHandle(false);

        // If dead-letter publication fails, retain the failed
        // record for another recovery cycle instead of silently
        // treating it as recovered.
        errorHandler.setResetStateOnRecoveryFailure(true);

        // Record delivery attempts for troubleshooting.
        // In production, prefer metrics and structured logs
        // over excessive logging of message contents.
        errorHandler.setRetryListeners((record, exception, deliveryAttempt) -> {
            log.warn("Kafka processing failed: topic={}, partition={}, offset={}, deliveryAttempt={}, exception={}",
                    record.topic(),
                    record.partition(),
                    record.offset(),
                    deliveryAttempt,
                    exception.getClass().getSimpleName());
        });

        return errorHandler;
    }
}
