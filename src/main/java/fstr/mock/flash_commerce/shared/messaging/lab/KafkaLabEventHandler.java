package fstr.mock.flash_commerce.shared.messaging.lab;

import fstr.mock.flash_commerce.shared.messaging.exception.InvalidEventException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.UUID;

/**
 * Handles lab events independently of Kafka transport details.
 * <p>
 * This separation allows the business handler to be tested
 * without starting a Kafka broker or listener container.
 */
@Service
@ConditionalOnProperty(name = {"app.messaging.kafka.enabled", "app.messaging.kafka.lab.enabled"}, havingValue = "true")
public class KafkaLabEventHandler {

    private static final Logger log = LoggerFactory.getLogger(KafkaLabEventHandler.class);

    private final JsonMapper jsonMapper;

    public KafkaLabEventHandler(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    /**
     * Validate and process an incoming JSON event.
     * <p>
     * Any exception must propagate to the caller so that
     * the Kafka error handler can decide whether to retry
     * or recover the failed record.
     */
    public void handle(String messageKey, String message) {

        JsonNode event = parseEvent(message);

        validateEvent(messageKey, event);

        // No real database transaction is performed in this lab.
        // A transactional business use case will replace this
        // simulated processing when the Inbox Pattern is introduced.

        log.info("Lab event processed: eventId={}, aggregateId={}, eventType={}",
                event.path("eventId").asText(),
                event.path("aggregateId").asText(),
                event.path("eventType").asText());
    }

    /**
     * Convert malformed JSON into a dedicated non-retryable
     * exception instead of exposing a serialization exception
     * directly to the application.
     */
    private JsonNode parseEvent(String message) {

        if (message == null || message.isBlank()) {
            throw new InvalidEventException("Event body must not be empty");
        }

        final JsonNode event;

        try {
            event = jsonMapper.readTree(message);

        } catch (JacksonException ex) {
            throw new InvalidEventException("Malformed event JSON", ex);
        }

        // Valid JSON is not necessarily a valid event.
        // Arrays, strings and JSON null violate this contract.
        if (event == null || !event.isObject()) {
            throw new InvalidEventException("Event must be a JSON object");
        }

        return event;
    }

    private void validateEvent(String messageKey, JsonNode event) {

        String eventId = requiredText(event, "eventId");

        String eventType = requiredText(event, "eventType");

        String aggregateId = requiredText(event, "aggregateId");

        String occurredAt = requiredText(event, "occurredAt");

        // Event identity is required for durable deduplication
        // when the Transactional Inbox is implemented.
        try {
            UUID.fromString(eventId);

        } catch (IllegalArgumentException ex) {
            throw new InvalidEventException("Invalid eventId format", ex);
        }

        // Reject unknown event types instead of accidentally
        // applying an incompatible business operation.
        if (!"LabPaymentEvent".equals(eventType)) {
            throw new InvalidEventException("Unsupported eventType: " + eventType);
        }

        // Validate the schema version explicitly.
        // Future versions may require a different handler.
        JsonNode version = event.path("eventVersion");

        if (!version.isIntegralNumber() || !version.canConvertToInt() || version.intValue() != 1) {
            throw new InvalidEventException("Unsupported eventVersion");
        }

        // The message key must match the aggregate identity.
        // Otherwise, related events may be routed to
        // different Kafka partitions.
        if (!aggregateId.equals(messageKey)) {
            throw new InvalidEventException("Message key does not match aggregateId");
        }

        try {
            Instant.parse(occurredAt);
        } catch (RuntimeException ex) {
            throw new InvalidEventException("Invalid occurredAt timestamp", ex);
        }

        // This lab expects an object-based payload.
        // Detailed payment field validation belongs to
        // the real payment event contract in a later lesson.
        if (!event.path("payload").isObject()) {
            throw new InvalidEventException("Missing or invalid event payload");
        }
    }

    private String requiredText(JsonNode event, String fieldName) {

        JsonNode field = event.path(fieldName);

        if (!field.isTextual() || field.asText().isBlank()) {
            throw new InvalidEventException("Missing or invalid field: " + fieldName);
        }

        return field.asText();
    }
}
