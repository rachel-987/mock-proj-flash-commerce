package fstr.mock.flash_commerce.payment.domain.model;

/**
 * Represents the current lifecycle state
 * of a payment transaction.
 */
public enum PaymentStatus {

    // Payment created but not yet processed.
    PENDING,

    // Payment processing has started.
    PROCESSING,

    // Payment has been confirmed successfully.
    SUCCEEDED,

    // Payment has been definitively rejected.
    FAILED,

    // The final payment outcome is uncertain.
    UNKNOWN,

    // A successful payment has been refunded.
    REFUNDED
}