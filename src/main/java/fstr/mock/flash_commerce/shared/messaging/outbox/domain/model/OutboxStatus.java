package fstr.mock.flash_commerce.shared.messaging.outbox.domain.model;

/**
 * Represents the publication lifecycle of an outbox event.
 * <p>
 * These statuses describe message delivery, not the
 * business status of the associated aggregate.
 */
public enum OutboxStatus {

    // Waiting for a publisher to claim the event.
    PENDING,

    // Temporarily owned by a publishing worker.
    PROCESSING,

    // Kafka publication has been acknowledged
    // and recorded successfully in the database.
    PUBLISHED,

    // Publication retry budget has been exhausted.
    // Requires operational investigation or recovery.
    FAILED
}