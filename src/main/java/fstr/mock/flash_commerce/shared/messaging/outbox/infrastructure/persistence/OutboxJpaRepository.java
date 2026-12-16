package fstr.mock.flash_commerce.shared.messaging.outbox.infrastructure.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

/**
 * Spring Data persistence interface.
 * <p>
 * Worker-specific locking queries will be introduced
 * when implementing the polling publisher.
 */
public interface OutboxJpaRepository extends JpaRepository<OutboxJpaEntity, UUID> {
}