package fstr.mock.flash_commerce.shared.messaging;

import fstr.mock.flash_commerce.shared.messaging.application.event.EventEnvelope;
import fstr.mock.flash_commerce.shared.messaging.exception.InvalidEventException;
import fstr.mock.flash_commerce.shared.messaging.lab.KafkaLabEventHandler;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class KafkaLabEventHandlerTest {

    private static final String ORDER_ID = "ORD-001";

    private static final UUID EVENT_ID = UUID.fromString("d1b64653-b259-43fb-917a-659c2688f905");

    private JsonMapper jsonMapper;

    private KafkaLabEventHandler handler;

    @BeforeEach
    void setUp() {

        jsonMapper = JsonMapper.builder().build();

        // Test the handler independently.
        // No Spring Context, Kafka Broker or database is needed.
        handler = new KafkaLabEventHandler(jsonMapper);
    }

    private String validEvent() {
        var envelope = new EventEnvelope<>(EVENT_ID, "LabPaymentEvent", 1, ORDER_ID, Instant.parse("2026-12-13T10:00:00Z"), Map.of("status", "SUCCEEDED", "currency", "VND"));

        return jsonMapper.writeValueAsString(envelope);
    }

    @Test
    void shouldProcessValidEvent() {
        assertDoesNotThrow(() -> handler.handle(ORDER_ID, validEvent()));
    }

    @Test
    void shouldRejectMalformedJson() {
        assertThrows(InvalidEventException.class, () -> handler.handle(ORDER_ID, "{ invalid-json"));
    }

    @Test
    void shouldRejectMissingEventId() {
        var event = jsonMapper.createObjectNode();

        event.put("eventType", "LabPaymentEvent");

        assertThrows(InvalidEventException.class, () -> handler.handle(ORDER_ID, event.toString()));
    }

    @Test
    void shouldRejectInvalidEventId() {
        String invalidEvent = validEvent().replace(EVENT_ID.toString(), "invalid-uuid");

        assertThrows(InvalidEventException.class, () -> handler.handle(ORDER_ID, invalidEvent));
    }

    @Test
    void shouldRejectUnsupportedEventType() {
        String invalidEvent = validEvent().replace("LabPaymentEvent", "UnsupportedEvent");

        assertThrows(InvalidEventException.class, () -> handler.handle(ORDER_ID, invalidEvent));
    }

    @Test
    void shouldRejectUnsupportedEventVersion() {
        var event = jsonMapper.readTree(validEvent());

        // Convert to an ObjectNode to modify the event version.
        var objectNode = (tools.jackson.databind.node.ObjectNode) event;

        objectNode.put("eventVersion", 99);

        assertThrows(InvalidEventException.class, () -> handler.handle(ORDER_ID, objectNode.toString()));
    }

    @Test
    void shouldRejectMismatchedMessageKey() {
        // The Kafka key and aggregate identity must match.
        assertThrows(InvalidEventException.class, () -> handler.handle("ORD-999", validEvent()));
    }

    @Test
    void shouldRejectInvalidPayload() {

        var event = (tools.jackson.databind.node.ObjectNode) jsonMapper.readTree(validEvent());

        event.putNull("payload");

        assertThrows(InvalidEventException.class, () -> handler.handle(ORDER_ID, event.toString()));
    }

    @Test
    void shouldRejectInvalidTimestamp() {

        var event = (tools.jackson.databind.node.ObjectNode) jsonMapper.readTree(validEvent());

        event.put("occurredAt", "invalid-timestamp");

        assertThrows(InvalidEventException.class, () -> handler.handle(ORDER_ID, event.toString()));
    }

    @Test
    void shouldRejectNonObjectJson() {
        assertThrows(InvalidEventException.class, () -> handler.handle(ORDER_ID, "[1, 2, 3]"));
    }
}
