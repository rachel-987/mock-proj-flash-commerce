package fstr.mock.flash_commerce.payment.application.event;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/**
 * Integration event payload representing a confirmed
 * successful payment.
 * <p>
 * This contract contains only the information required
 * by downstream consumers.
 * <p>
 * Do not expose JPA entities, internal payment versions
 * or sensitive gateway credentials through this event.
 */
public record PaymentSucceededEvent(

        UUID paymentId,

        UUID orderId,

        BigDecimal amount,

        String currency,

        String gatewayTransactionId

) {

    public PaymentSucceededEvent {

        Objects.requireNonNull(paymentId, "paymentId");

        Objects.requireNonNull(orderId, "orderId");

        Objects.requireNonNull(amount, "amount");

        // A successful payment must represent
        // a positive monetary amount.
        if (amount.signum() <= 0) {

            throw new IllegalArgumentException("amount must be positive");
        }

        // FlashCommerce currently supports VND only.
        if (!"VND".equals(currency)) {

            throw new IllegalArgumentException("Unsupported currency");
        }

        // A confirmed successful payment must contain
        // the external gateway transaction identity.
        if (gatewayTransactionId == null || gatewayTransactionId.isBlank()) {

            throw new IllegalArgumentException("gatewayTransactionId must not be blank");
        }
    }
}
