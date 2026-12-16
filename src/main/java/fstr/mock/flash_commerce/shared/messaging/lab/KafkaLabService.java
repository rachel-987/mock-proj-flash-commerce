package fstr.mock.flash_commerce.shared.messaging.lab;

import fstr.mock.flash_commerce.shared.messaging.application.event.EventEnvelope;
import fstr.mock.flash_commerce.shared.messaging.application.event.PublishReceipt;
import fstr.mock.flash_commerce.shared.messaging.application.port.out.EventPublisher;

import org.springframework.beans.factory.annotation.Value;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.concurrent.CompletionStage;

@Service
@ConditionalOnProperty(
        name = {"app.messaging.kafka.enabled", "app.messaging.kafka.lab.enabled"},
        havingValue = "true")
public class KafkaLabService {

    private final EventPublisher eventPublisher;

    private final String topic;

    public KafkaLabService(
            EventPublisher eventPublisher,
            @Value("${app.messaging.kafka.lab.topic}") String topic
    ) {
        this.eventPublisher = eventPublisher;
        this.topic = topic;
    }

    public EventEnvelope<LabEventPayload> createEvent(String orderId, LabEventPayload payload) {
        return EventEnvelope.create("LabPaymentEvent", orderId, payload, Instant.now());
    }

    public CompletionStage<PublishReceipt> publish(EventEnvelope<LabEventPayload> event) {
        return eventPublisher.publish(topic, event.aggregateId(), event);
    }
}
