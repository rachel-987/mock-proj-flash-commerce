package fstr.mock.flash_commerce.shared.messaging.infrastructure.kafka;

import fstr.mock.flash_commerce.shared.messaging.application.event.EventEnvelope;
import fstr.mock.flash_commerce.shared.messaging.application.event.PublishReceipt;
import fstr.mock.flash_commerce.shared.messaging.application.port.out.EventPublisher;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import org.springframework.kafka.core.KafkaTemplate;

import org.springframework.stereotype.Component;

import tools.jackson.databind.json.JsonMapper;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * Kafka implementation of the outbound event port.
 */
@Component
@ConditionalOnProperty(name = "app.messaging.kafka.enabled", havingValue = "true")
public class KafkaEventPublisher implements EventPublisher {

    private static final Logger log = LoggerFactory.getLogger(KafkaEventPublisher.class);

    private final KafkaTemplate<String, String> kafkaTemplate;

    private final JsonMapper jsonMapper;

    public KafkaEventPublisher(KafkaTemplate<String, String> kafkaTemplate, JsonMapper jsonMapper) {
        this.kafkaTemplate = kafkaTemplate;
        this.jsonMapper = jsonMapper;
    }

    @Override
    public CompletionStage<PublishReceipt> publish(String destination, String key, EventEnvelope<?> event) {

        Objects.requireNonNull(event, "event");

        if (destination == null || destination.isBlank()) {
            throw new IllegalArgumentException("destination must not be blank");
        }

        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("key must not be blank");
        }

        try {
            String json = jsonMapper.writeValueAsString(event);

            return kafkaTemplate.send(destination, key, json).thenApply(result -> {
                        var metadata = result.getRecordMetadata();
                        return new PublishReceipt(metadata.topic(), metadata.partition(), metadata.offset());
                    })

                    .whenComplete((receipt, error) -> {
                        if (error != null) {
                            log.error("Event publication failed: eventId={}, topic={}", event.eventId(), destination, error);

                        } else {
                            log.info("Event published: eventId={}, topic={}, partition={}, offset={}", event.eventId(), receipt.destination(), receipt.partition(), receipt.offset());
                        }
                    });
        } catch (RuntimeException ex) {
            return CompletableFuture.failedFuture(ex);
        }
    }
}
