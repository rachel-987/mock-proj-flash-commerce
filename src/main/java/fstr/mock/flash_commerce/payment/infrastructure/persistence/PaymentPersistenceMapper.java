package fstr.mock.flash_commerce.payment.infrastructure.persistence;

import fstr.mock.flash_commerce.payment.domain.model.Payment;

/**
 * Maps between the pure domain aggregate
 * and its JPA persistence representation.
 *
 * No business logic should be implemented here.
 */
public final class PaymentPersistenceMapper {

    private PaymentPersistenceMapper() {
    }

    /**
     * Convert a domain aggregate into a JPA entity.
     */
    public static PaymentJpaEntity toEntity(Payment payment) {

        return new PaymentJpaEntity(
                payment.getId(),
                payment.getOrderId(),
                payment.getAmount(),
                payment.getCurrency(),
                payment.getStatus(),
                payment.getIdempotencyKey(),
                payment.getGatewayTransactionId(),
                payment.getFailureReason(),
                payment.getCreatedAt(),
                payment.getUpdatedAt(),
                payment.getVersion()
        );
    }

    /**
     * Reconstruct the domain aggregate
     * from persisted data.
     */
    public static Payment toDomain(PaymentJpaEntity entity) {

        return Payment.rehydrate(
                entity.getId(),
                entity.getOrderId(),
                entity.getAmount(),
                entity.getCurrency(),
                entity.getIdempotencyKey(),
                entity.getStatus(),
                entity.getGatewayTransactionId(),
                entity.getFailureReason(),
                entity.getCreatedAt(),
                entity.getUpdatedAt(),
                entity.getVersion()
        );
    }
}