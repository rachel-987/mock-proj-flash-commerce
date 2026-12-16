package fstr.mock.flash_commerce.payment.application.port.out;

import fstr.mock.flash_commerce.payment.application.event.PaymentFailedEvent;
import fstr.mock.flash_commerce.payment.application.event.PaymentSucceededEvent;

import java.time.Instant;

/**
 * Outbound port for recording payment integration events.
 * <p>
 * The application layer depends on this contract rather
 * than Kafka, Jackson or the outbox persistence mechanism.
 * <p>
 * Implementations must record events durably inside
 * the caller's active payment transaction.
 */
public interface PaymentEventPort {

    /**
     * Record a confirmed successful payment.
     * <p>
     * Returning successfully means that the event has
     * been recorded in the current transaction, not
     * necessarily published to the external broker.
     */
    void recordSucceeded(PaymentSucceededEvent event, Instant occurredAt);

    /**
     * Record a definitive payment failure.
     * <p>
     * Unknown payment outcomes must be reconciled before
     * invoking this operation.
     */
    void recordFailed(PaymentFailedEvent event, Instant occurredAt);
}
