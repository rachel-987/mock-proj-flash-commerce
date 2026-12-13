package fstr.mock.flash_commerce.shared.messaging.exception;

/**
 * Indicates that an incoming event violates the event contract.
 * <p>
 * Retrying the same invalid message will not fix its content.
 * Therefore, this exception should be classified as non-retryable
 * and routed directly to the dead letter topic.
 */
public class InvalidEventException extends RuntimeException {

    public InvalidEventException(String message) {
        super(message);
    }

    public InvalidEventException(String message, Throwable cause) {
        super(message, cause);
    }
}
