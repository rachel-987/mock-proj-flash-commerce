package fstr.mock.flash_commerce.payment.application.dto;

import fstr.mock.flash_commerce.payment.domain.model.Payment;
import fstr.mock.flash_commerce.payment.domain.model.PaymentStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Application response for payment use cases.
 * <p>
 * Does not expose persistence-specific fields
 * or the gateway idempotency key.
 */
public record PaymentResponse(

        UUID id,

        UUID orderId,

        BigDecimal amount,

        String currency,

        PaymentStatus status,

        String gatewayTransactionId,

        String failureReason,

        Instant createdAt,

        Instant updatedAt

) {

    public static PaymentResponse from(Payment payment) {

        return new PaymentResponse(

                payment.getId(),

                payment.getOrderId(),

                payment.getAmount(),

                payment.getCurrency(),

                payment.getStatus(),

                payment.getGatewayTransactionId(),

                payment.getFailureReason(),

                payment.getCreatedAt(),

                payment.getUpdatedAt());
    }
}
