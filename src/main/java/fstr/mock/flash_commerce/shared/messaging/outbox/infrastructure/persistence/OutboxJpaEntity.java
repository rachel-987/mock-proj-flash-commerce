package fstr.mock.flash_commerce.shared.messaging.outbox.infrastructure.persistence;

import fstr.mock.flash_commerce.shared.messaging.outbox.domain.model.OutboxStatus;

import jakarta.persistence.*;

import java.time.Instant;
import java.util.UUID;

/**
 * JPA persistence representation of an outbox event.
 * <p>
 * Business event fields are immutable after insertion.
 * Publication metadata may be updated by future workers.
 */
@Entity
@Table(name = "outbox_events", indexes = {@Index(name = "idx_outbox_status_next_attempt", columnList = "status,next_attempt_at,created_at"), @Index(name = "idx_outbox_status_locked_until", columnList = "status,locked_until"), @Index(name = "idx_outbox_aggregate", columnList = "aggregate_type,aggregate_id")})
public class OutboxJpaEntity {

    @Id
    @Column(nullable = false, updatable = false)
    UUID id;

    @Column(name = "aggregate_type", nullable = false, updatable = false, length = 100)
    String aggregateType;

    @Column(name = "aggregate_id", nullable = false, updatable = false, length = 128)
    String aggregateId;

    @Column(name = "event_type", nullable = false, updatable = false, length = 100)
    String eventType;

    @Column(name = "event_version", nullable = false, updatable = false)
    int eventVersion;

    @Column(nullable = false, updatable = false, length = 249)
    String destination;

    @Column(name = "message_key", nullable = false, updatable = false, length = 128)
    String messageKey;

    // Store the complete serialized event envelope.
    // Avoid @Lob because PostgreSQL TEXT is sufficient
    // for the expected event payload size.
    @Column(nullable = false, updatable = false, columnDefinition = "TEXT")
    String payload;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    OutboxStatus status;

    @Column(name = "attempt_count", nullable = false)
    int attemptCount;

    @Column(name = "next_attempt_at", nullable = false)
    Instant nextAttemptAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    Instant updatedAt;

    @Column(name = "published_at")
    Instant publishedAt;

    @Column(name = "locked_until")
    Instant lockedUntil;

    @Column(name = "lock_token")
    UUID lockToken;

    @Column(name = "last_error", length = 1000)
    String lastError;

    /**
     * Optimistic locking version managed by Hibernate.
     * <p>
     * Use nullable Long instead of primitive long so
     * new and persisted entities can be distinguished.
     */
    @Version
    @Column(nullable = false)
    Long version;

    // Required by JPA.
    protected OutboxJpaEntity() {
    }
}