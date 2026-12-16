package fstr.mock.flash_commerce.shared.messaging.application.event;

/**
 * Result of an acknowledged event publication.
 * <p>
 * Does not expose Kafka client types to callers.
 */
public record PublishReceipt(
        String destination,
        int partition,
        long offset
) {
}