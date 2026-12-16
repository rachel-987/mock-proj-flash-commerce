package fstr.mock.flash_commerce.order.application.port.out;

public class DuplicateOrderKeyException
        extends RuntimeException {

    public DuplicateOrderKeyException(Throwable cause) {
        super("Duplicate order idempotency key", cause);
    }
}