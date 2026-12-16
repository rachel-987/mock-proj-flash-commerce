package fstr.mock.flash_commerce.shared.messaging.outbox.infrastructure.persistence;

import fstr.mock.flash_commerce.shared.messaging.outbox.domain.model.OutboxEvent;
import fstr.mock.flash_commerce.shared.messaging.outbox.domain.model.OutboxStatus;
import fstr.mock.flash_commerce.shared.messaging.outbox.application.port.out.OutboxRepository;

import jakarta.persistence.EntityManager;

import org.springframework.stereotype.Repository;

import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

/**
 * PostgreSQL/JPA implementation of the outbox repository.
 */
@Repository
public class OutboxPersistenceAdapter
        implements OutboxRepository {

    private final OutboxJpaRepository jpaRepository;

    private final EntityManager entityManager;

    public OutboxPersistenceAdapter(
            OutboxJpaRepository jpaRepository,
            EntityManager entityManager) {
        this.jpaRepository = jpaRepository;

        this.entityManager = entityManager;
    }

    @Override
    @Transactional(
            propagation = Propagation.MANDATORY
    )
    public OutboxEvent append(OutboxEvent event) {

        // An outbox append must never start an independent
        // transaction. It belongs to the business transaction.
        //
        // MANDATORY enforces this requirement at runtime.

        if (event.getVersion() != null
                || event.getStatus() != OutboxStatus.PENDING
                || event.getAttemptCount() != 0)
        {
            throw new IllegalArgumentException("Only new pending events can be appended");
        }

        var entity = OutboxPersistenceMapper.toEntity(event);

        // Use persist instead of merge because this operation
        // must insert a new immutable event.
        //
        // A duplicate event ID must fail rather than overwrite
        // an already persisted event.
        entityManager.persist(entity);

        // Flush to detect database constraint violations
        // and initialize the entity version.
        //
        // IMPORTANT:
        // Flush is not commit. The caller still owns the
        // transaction boundary and may roll everything back.
        entityManager.flush();

        return OutboxPersistenceMapper.toDomain(entity);
    }

    @Override
    public Optional<OutboxEvent> findById(UUID eventId) {
        return jpaRepository.findById(eventId).map(OutboxPersistenceMapper::toDomain);
    }
}