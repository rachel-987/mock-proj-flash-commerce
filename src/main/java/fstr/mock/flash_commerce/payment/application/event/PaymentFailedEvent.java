package fstr.mock.flash_commerce.payment.application.event;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/**
 * Integration event payload representing a definitive
 * payment failure.
 * <p>
 * A timeout or an unknown gateway response must not
 * automatically produce this event.
 * <p>
 * Downstream consumers may use this event to initiate
 * order cancellation and inventory compensation.
 */
public record PaymentFailedEvent(

        UUID paymentId,

        UUID orderId,

        BigDecimal amount,

        String currency,

        String failureReason

) {

    public PaymentFailedEvent {

        Objects.requireNonNull(paymentId, "paymentId");

        Objects.requireNonNull(orderId, "orderId");

        Objects.requireNonNull(amount, "amount");

        if (amount.signum() <= 0) {

            throw new IllegalArgumentException("amount must be positive");
        }

        if (!"VND".equals(currency)) {

            throw new IllegalArgumentException("Unsupported currency");
        }

        // Prefer a sanitized business failure code.
        // Never include credentials or raw gateway
        // response bodies in integration events.
        if (failureReason == null || failureReason.isBlank()) {

            throw new IllegalArgumentException("failureReason must not be blank");
        }
    }
}
