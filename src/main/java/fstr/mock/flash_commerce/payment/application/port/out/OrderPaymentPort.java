package fstr.mock.flash_commerce.payment.application.port.out;

import java.util.Optional;
import java.util.UUID;

/**
 * Output port for coordinating order payment operations.
 * <p>
 * All methods must participate in the caller's
 * local database transaction.
 */
public interface OrderPaymentPort {

    /**
     * Loads the order while holding a write lock
     * until the current transaction completes.
     */
    Optional<OrderPaymentSnapshot> findByOrderId(UUID orderId);

    /**
     * Protects the order reservation before
     * invoking the external payment gateway.
     */
    void claimForPayment(UUID orderId);

    /**
     * Confirms an order and its reservations
     * after a successful payment.
     */
    void completePayment(UUID orderId);

    /**
     * Cancels an order and releases reservations
     * after a definitive payment failure.
     */
    void failPayment(UUID orderId);
}