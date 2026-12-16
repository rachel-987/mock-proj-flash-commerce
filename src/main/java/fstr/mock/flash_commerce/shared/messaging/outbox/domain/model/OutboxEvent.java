package fstr.mock.flash_commerce.shared.messaging.outbox.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Represents a durable event waiting to be published
 * to an external messaging system.
 * <p>
 * The event identity and serialized content are immutable.
 * Retries must reuse the original event ID and payload
 * to support downstream consumer deduplication.
 * <p>
 * Publication state transitions will be implemented
 * together with the polling publisher in later lessons.
 */
public final class OutboxEvent {

    private final UUID id;

    private final String aggregateType;

    private final String aggregateId;

    private final String eventType;

    private final int eventVersion;

    private final String destination;

    private final String messageKey;

    private final String payload;

    private final OutboxStatus status;

    private final int attemptCount;

    private final Instant nextAttemptAt;

    private final Instant createdAt;

    private final Instant updatedAt;

    private final Instant publishedAt;

    private final Instant lockedUntil;

    private final UUID lockToken;

    private final String lastError;

    private final Long version;

    private OutboxEvent(
            UUID id,
            String aggregateType,
            String aggregateId,
            String eventType,
            int eventVersion,
            String destination,
            String messageKey,
            String payload,
            OutboxStatus status,
            int attemptCount,
            Instant nextAttemptAt,
            Instant createdAt,
            Instant updatedAt,
            Instant publishedAt,
            Instant lockedUntil,
            UUID lockToken,
            String lastError,
            Long version) {

        this.id = Objects.requireNonNull(id, "id");

        this.aggregateType = requireText(aggregateType, "aggregateType", 100);

        this.aggregateId = requireText(aggregateId, "aggregateId", 128);

        this.eventType = requireText(eventType, "eventType", 100);

        this.destination = requireText(destination, "destination", 249);

        this.messageKey = requireText(messageKey, "messageKey", 128);

        this.payload = Objects.requireNonNull(payload, "payload");

        if (payload.isBlank()) {
            throw new IllegalArgumentException("payload must not be blank");
        }

        if (eventVersion < 1) {
            throw new IllegalArgumentException("eventVersion must be positive");
        }

        if (attemptCount < 0) {
            throw new IllegalArgumentException("attemptCount must not be negative");
        }

        if (version != null && version < 0) {
            throw new IllegalArgumentException("version must not be negative");
        }

        this.eventVersion = eventVersion;

        this.status = Objects.requireNonNull(status, "status");

        this.attemptCount = attemptCount;

        this.nextAttemptAt = Objects.requireNonNull(nextAttemptAt, "nextAttemptAt");

        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");

        this.updatedAt = Objects.requireNonNull(updatedAt, "updatedAt");

        this.publishedAt = publishedAt;

        this.lockedUntil = lockedUntil;

        this.lockToken = lockToken;

        this.lastError = lastError;

        this.version = version;

        validateState();
    }

    /**
     * Creates a new pending event.
     * <p>
     * The ID comes from EventEnvelope rather than being
     * generated again inside the outbox.
     * <p>
     * This guarantees that the database identity and
     * downstream deduplication identity are identical.
     */
    public static OutboxEvent create(
            UUID id,
            String aggregateType,
            String aggregateId,
            String eventType,
            int eventVersion,
            String destination,
            String messageKey,
            String payload,
            Instant now) {

        return new OutboxEvent(
                id,
                aggregateType,
                aggregateId,
                eventType,
                eventVersion,
                destination,
                messageKey,
                payload,
                OutboxStatus.PENDING,
                0,
                now,
                now,
                now,
                null,
                null,
                null,
                null,
                null);
    }

    /**
     * Reconstructs persisted state without generating
     * a new event ID or resetting publication metadata.
     */
    public static OutboxEvent rehydrate(
            UUID id,
            String aggregateType,
            String aggregateId,
            String eventType,
            int eventVersion,
            String destination,
            String messageKey,
            String payload,
            OutboxStatus status,
            int attemptCount,
            Instant nextAttemptAt,
            Instant createdAt,
            Instant updatedAt,
            Instant publishedAt,
            Instant lockedUntil,
            UUID lockToken,
            String lastError,
            Long version) {

        return new OutboxEvent(
                id,
                aggregateType,
                aggregateId,
                eventType,
                eventVersion,
                destination,
                messageKey,
                payload,
                status,
                attemptCount,
                nextAttemptAt,
                createdAt,
                updatedAt,
                publishedAt,
                lockedUntil,
                lockToken,
                lastError,
                version);
    }

    /**
     * Returns whether this event is eligible for an initial
     * publication attempt or a scheduled retry.
     * <p>
     * Lease recovery is intentionally excluded here.
     * It will be implemented with concurrent worker claiming.
     */
    public boolean isReadyToPublish(Instant now) {

        Objects.requireNonNull(now, "now");

        return status == OutboxStatus.PENDING && !nextAttemptAt.isAfter(now);
    }

    private void validateState() {

        if (updatedAt.isBefore(createdAt)) {
            throw new IllegalArgumentException("updatedAt must not precede createdAt");
        }

        if (nextAttemptAt.isBefore(createdAt)) {
            throw new IllegalArgumentException("nextAttemptAt must not precede createdAt");
        }

        // Processing events must have a valid worker lease.
        if (status == OutboxStatus.PROCESSING) {
            if (lockToken == null || lockedUntil == null) {
                throw new IllegalArgumentException("PROCESSING event requires a worker lease");
            }

            if (!lockedUntil.isAfter(updatedAt)) {
                throw new IllegalArgumentException("lockedUntil must be after updatedAt");
            }
        } else {

            // Non-processing events must not retain
            // ownership information from previous workers.
            if (lockToken != null || lockedUntil != null) {
                throw new IllegalArgumentException("Only PROCESSING events may have a lease");
            }
        }

        if (status == OutboxStatus.PUBLISHED) {
            if (publishedAt == null || publishedAt.isBefore(createdAt) || publishedAt.isAfter(updatedAt)) {
                throw new IllegalArgumentException("Invalid publication timestamp");
            }

        } else if (publishedAt != null) {
            throw new IllegalArgumentException("Only PUBLISHED events may have publishedAt");
        }

        if (lastError != null && lastError.length() > 1000) {
            throw new IllegalArgumentException("lastError exceeds maximum length");
        }

        if (status == OutboxStatus.FAILED && (lastError == null || lastError.isBlank())) {
            throw new IllegalArgumentException("FAILED event requires an error reason");
        }
    }

    private static String requireText(String value, String fieldName, int maxLength) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " must not be blank");
        }

        if (value.length() > maxLength) {
            throw new IllegalArgumentException(fieldName + " exceeds maximum length");
        }

        return value;
    }

    public UUID getId() {
        return id;
    }

    public String getAggregateType() {
        return aggregateType;
    }

    public String getAggregateId() {
        return aggregateId;
    }

    public String getEventType() {
        return eventType;
    }

    public int getEventVersion() {
        return eventVersion;
    }

    public String getDestination() {
        return destination;
    }

    public String getMessageKey() {
        return messageKey;
    }

    public String getPayload() {
        return payload;
    }

    public OutboxStatus getStatus() {
        return status;
    }

    public int getAttemptCount() {
        return attemptCount;
    }

    public Instant getNextAttemptAt() {
        return nextAttemptAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public Instant getPublishedAt() {
        return publishedAt;
    }

    public Instant getLockedUntil() {
        return lockedUntil;
    }

    public UUID getLockToken() {
        return lockToken;
    }

    public String getLastError() {
        return lastError;
    }

    public Long getVersion() {
        return version;
    }
}