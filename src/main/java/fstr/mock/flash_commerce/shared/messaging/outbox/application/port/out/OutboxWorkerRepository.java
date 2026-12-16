package fstr.mock.flash_commerce.shared.messaging.outbox.application.port.out;

import fstr.mock.flash_commerce.shared.messaging.outbox.domain.model.OutboxClaim;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/**
 * Persistence port for the outbox publishing lifecycle.
 * <p>
 * Implementations must use atomic state transitions
 * and verify the ownership token before modifying
 * a claimed event.
 */
public interface OutboxWorkerRepository {

    /**
     * Atomically claim one eligible event.
     * <p>
     * Eligible events include pending events whose
     * retry time has arrived and expired worker claims.
     */
    Optional<OutboxClaim> claimNext(String destination, Duration leaseDuration, int maxAttempts);

    /**
     * Record successful broker acknowledgment.
     * <p>
     * Returns false when the worker no longer owns
     * the event.
     */
    boolean markPublished(UUID eventId, UUID lockToken);

    /**
     * Schedule a retry or mark the event as failed
     * when its retry budget is exhausted.
     */
    boolean markPublicationFailed(UUID eventId, UUID lockToken, String error, Duration retryDelay, int maxAttempts);
}
