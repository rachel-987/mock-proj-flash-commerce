package fstr.mock.flash_commerce.shared.messaging.infrastructure.kafka;

import fstr.mock.flash_commerce.shared.messaging.application.event.PublishReceipt;
import fstr.mock.flash_commerce.shared.messaging.application.port.out.RawEventPublisher;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * Kafka implementation of the raw event publishing port.
 * <p>
 * The payload is already serialized by OutboxService.
 * No Jackson dependency is required in this adapter.
 */
@Component
@ConditionalOnProperty(name = "app.messaging.kafka.enabled", havingValue = "true")
public class KafkaRawEventPublisher implements RawEventPublisher {

    private final KafkaTemplate<String, String> kafkaTemplate;

    public KafkaRawEventPublisher(KafkaTemplate<String, String> kafkaTemplate) {
        this.kafkaTemplate = kafkaTemplate;
    }

    @Override
    public CompletionStage<PublishReceipt> publish(String destination, String key, String payload) {

        try {

            // Send the stored event without modifying its content.
            //
            // A successful future indicates that the producer
            // received the acknowledgment required by its
            // configured Kafka acknowledgment policy.
            return kafkaTemplate.send(destination, key, payload).thenApply(result -> {

                var metadata = result.getRecordMetadata();

                return new PublishReceipt(metadata.topic(), metadata.partition(), metadata.offset());
            });

        } catch (RuntimeException ex) {

            // KafkaTemplate.send can fail synchronously,
            // before returning a CompletableFuture.
            //
            // Normalize both synchronous and asynchronous
            // failures into the same completion-stage contract.
            return CompletableFuture.failedFuture(ex);
        }
    }
}
