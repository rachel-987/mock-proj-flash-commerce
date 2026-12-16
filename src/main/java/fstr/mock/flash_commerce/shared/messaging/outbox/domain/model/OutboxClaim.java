package fstr.mock.flash_commerce.shared.messaging.outbox.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Represents an outbox event claimed by a publishing worker.
 * <p>
 * The claim contains everything required to publish the
 * event outside the database transaction.
 * <p>
 * It is not a managed JPA entity.
 */
public record OutboxClaim(

        UUID eventId,

        String destination,

        String messageKey,

        String payload,

        int attemptCount,

        UUID lockToken,

        Instant lockedUntil

) {

    public OutboxClaim {

        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(destination, "destination");
        Objects.requireNonNull(messageKey, "messageKey");
        Objects.requireNonNull(payload, "payload");
        Objects.requireNonNull(lockToken, "lockToken");
        Objects.requireNonNull(lockedUntil, "lockedUntil");

        if (attemptCount < 1) {

            throw new IllegalArgumentException("Claim attempt count must be positive");
        }
    }
}
