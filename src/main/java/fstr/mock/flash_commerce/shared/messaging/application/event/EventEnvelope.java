package fstr.mock.flash_commerce.shared.messaging.application.event;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Transport-independent event envelope.
 * <p>
 * The envelope contains metadata required for
 * tracing, versioning and event deduplication.
 */
public record EventEnvelope<T>(
        UUID eventId,
        String eventType,
        int eventVersion,
        String aggregateId,
        Instant occurredAt,
        T payload

) {

    public EventEnvelope {

        Objects.requireNonNull(eventId, "eventId");

        Objects.requireNonNull(occurredAt, "occurredAt");

        Objects.requireNonNull(payload, "payload");

        if (eventType == null || eventType.isBlank()) {
            throw new IllegalArgumentException("eventType must not be blank");
        }

        if (eventVersion < 1) {
            throw new IllegalArgumentException("eventVersion must be positive");
        }

        if (aggregateId == null || aggregateId.isBlank()) {
            throw new IllegalArgumentException("aggregateId must not be blank");
        }
    }

    public static <T> EventEnvelope<T> create(
            String eventType,
            String aggregateId,
            T payload,
            Instant occurredAt
    ) {
        return new EventEnvelope<>(
                UUID.randomUUID(),
                eventType,
                1,
                aggregateId,
                occurredAt,
                payload);
    }
}
