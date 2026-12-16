package fstr.mock.flash_commerce.payment.application.port.out;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/**
 * Input contract for charging an external payment.
 * <p>
 * All business data must come from the persisted
 * Payment aggregate, not directly from the client.
 */
public record PaymentGatewayRequest(

        UUID paymentId,

        UUID orderId,

        BigDecimal amount,

        String currency,

        String idempotencyKey

) {

    public PaymentGatewayRequest {

        Objects.requireNonNull(paymentId, "Payment ID is required");

        Objects.requireNonNull(orderId, "Order ID is required");

        if (amount == null || amount.signum() <= 0) {

            throw new IllegalArgumentException("Payment amount must be positive");
        }

        if (!"VND".equals(currency)) {

            throw new IllegalArgumentException("Unsupported payment currency");
        }

        if (idempotencyKey == null || idempotencyKey.isBlank()) {

            throw new IllegalArgumentException("Idempotency key is required");
        }
    }
}