package fstr.mock.flash_commerce.shared.messaging.outbox.application.port.out;

import fstr.mock.flash_commerce.shared.messaging.outbox.domain.model.OutboxEvent;

import java.util.Optional;
import java.util.UUID;

/**
 * Outbound persistence port for durable outbox events.
 * <p>
 * The application layer depends on this abstraction
 * rather than Spring Data JPA or PostgreSQL.
 */
public interface OutboxRepository {

    /**
     * Inserts a new outbox event.
     * <p>
     * Must participate in the caller's business transaction.
     * Must not silently overwrite an existing event.
     */
    OutboxEvent append(OutboxEvent event);

    /**
     * Loads the persisted publication state.
     */
    Optional<OutboxEvent> findById(UUID eventId);
}