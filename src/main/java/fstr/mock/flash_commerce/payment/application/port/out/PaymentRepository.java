package fstr.mock.flash_commerce.payment.application.port.out;

import fstr.mock.flash_commerce.payment.domain.model.Payment;

import java.util.Optional;
import java.util.UUID;

/**
 * Output port for payment persistence.
 * <p>
 * The application layer depends on this abstraction
 * instead of depending directly on Spring Data JPA.
 */
public interface PaymentRepository {

    /**
     * Persist a new payment or update an existing one.
     * <p>
     * Returns the persisted aggregate, including
     * the latest optimistic locking version.
     */
    Payment save(Payment payment);

    /**
     * Find a payment by its aggregate identifier.
     */
    Optional<Payment> findById(UUID id);

    /**
     * Find the payment associated with an order.
     * <p>
     * Each order currently supports one payment.
     */
    Optional<Payment> findByOrderId(UUID orderId);

    /**
     * Find an existing payment by its idempotency key.
     */
    Optional<Payment> findByIdempotencyKey(String idempotencyKey);

    /**
     * Find a payment by the external gateway
     * transaction identifier.
     * <p>
     * Useful for reconciliation and callback processing.
     */
    Optional<Payment> findByGatewayTransactionId(String gatewayTransactionId);
}