package fstr.mock.flash_commerce.payment.application.port.out;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/**
 * Minimal order information required by the payment module.
 * <p>
 * This snapshot must be obtained from a trusted
 * server-side order source, never from a client request.
 */
public record OrderPaymentSnapshot(

        UUID orderId,

        BigDecimal amount,

        String currency,

        boolean payable

) {

    public OrderPaymentSnapshot {

        Objects.requireNonNull(orderId, "Order ID is required");

        if (amount == null || amount.signum() <= 0) {

            throw new IllegalArgumentException("Order amount must be positive");
        }

        if (!"VND".equals(currency)) {

            throw new IllegalArgumentException("Unsupported currency");
        }
    }
}