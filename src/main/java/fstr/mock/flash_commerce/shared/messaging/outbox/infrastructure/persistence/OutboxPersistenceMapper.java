package fstr.mock.flash_commerce.shared.messaging.outbox.infrastructure.persistence;

import fstr.mock.flash_commerce.shared.messaging.outbox.domain.model.OutboxEvent;

/**
 * Maps between the pure domain model and the JPA entity.
 *
 * Mapping keeps persistence annotations and ORM-specific
 * behavior outside the application-facing model.
 */
public final class OutboxPersistenceMapper {

    private OutboxPersistenceMapper() {
    }

    public static OutboxJpaEntity toEntity(OutboxEvent event
    ) {

        var entity = new OutboxJpaEntity();

        entity.id = event.getId();

        entity.aggregateType = event.getAggregateType();

        entity.aggregateId = event.getAggregateId();

        entity.eventType = event.getEventType();

        entity.eventVersion = event.getEventVersion();

        entity.destination = event.getDestination();

        entity.messageKey = event.getMessageKey();

        entity.payload = event.getPayload();

        entity.status = event.getStatus();

        entity.attemptCount = event.getAttemptCount();

        entity.nextAttemptAt = event.getNextAttemptAt();

        entity.createdAt = event.getCreatedAt();

        entity.updatedAt = event.getUpdatedAt();

        entity.publishedAt = event.getPublishedAt();

        entity.lockedUntil = event.getLockedUntil();

        entity.lockToken = event.getLockToken();

        entity.lastError = event.getLastError();

        entity.version = event.getVersion();

        return entity;
    }

    public static OutboxEvent toDomain(
            OutboxJpaEntity entity
    ) {

        // Preserve all publication metadata when loading
        // an existing event from the database.
        return OutboxEvent.rehydrate(
                entity.id,
                entity.aggregateType,
                entity.aggregateId,
                entity.eventType,
                entity.eventVersion,
                entity.destination,
                entity.messageKey,
                entity.payload,
                entity.status,
                entity.attemptCount,
                entity.nextAttemptAt,
                entity.createdAt,
                entity.updatedAt,
                entity.publishedAt,
                entity.lockedUntil,
                entity.lockToken,
                entity.lastError,
                entity.version
        );
    }
}