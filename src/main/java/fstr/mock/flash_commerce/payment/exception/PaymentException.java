package fstr.mock.flash_commerce.payment.exception;

/**
 * Application-level payment exception.
 * <p>
 * Can later be mapped to the project's
 * global error handling mechanism.
 */
public class PaymentException extends RuntimeException {

    private final Code code;

    public enum Code {

        ORDER_NOT_FOUND,

        ORDER_NOT_PAYABLE,

        PAYMENT_NOT_FOUND,

        PAYMENT_AMOUNT_MISMATCH,

        PAYMENT_CONFLICT,

        ACTIVE_TRANSACTION_NOT_ALLOWED,

        INVALID_ORDER_SNAPSHOT
    }

    public PaymentException(Code code, String message) {

        super(message);

        this.code = code;
    }

    public Code getCode() {

        return code;
    }
}