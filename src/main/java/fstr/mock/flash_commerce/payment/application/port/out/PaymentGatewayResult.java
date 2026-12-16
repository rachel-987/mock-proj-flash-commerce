package fstr.mock.flash_commerce.payment.application.port.out;

/**
 * Result returned by the external payment gateway.
 * <p>
 * UNKNOWN means that the final financial outcome
 * cannot currently be determined.
 */
public record PaymentGatewayResult(

        Status status,

        String transactionId,

        String reason

) {

    public enum Status {

        SUCCEEDED,

        FAILED,

        UNKNOWN
    }

    public PaymentGatewayResult {

        if (status == null) {

            throw new IllegalArgumentException("Gateway status is required");
        }

        if (status == Status.SUCCEEDED) {

            if (transactionId == null || transactionId.isBlank()) {

                throw new IllegalArgumentException("Successful payment requires transaction ID");
            }

            if (reason != null) {

                throw new IllegalArgumentException("Successful payment must not contain failure reason");
            }

        } else {

            if (reason == null || reason.isBlank()) {

                throw new IllegalArgumentException("Gateway result requires a reason");
            }
        }
    }

    public static PaymentGatewayResult succeeded(String transactionId) {

        return new PaymentGatewayResult(Status.SUCCEEDED, transactionId, null);
    }

    public static PaymentGatewayResult failed(String reason) {

        return new PaymentGatewayResult(Status.FAILED, null, reason);
    }

    public static PaymentGatewayResult unknown(String reason) {

        return new PaymentGatewayResult(Status.UNKNOWN, null, reason);
    }

    public boolean isSucceeded() {

        return status == Status.SUCCEEDED;
    }

    public boolean isFailed() {

        return status == Status.FAILED;
    }

    public boolean isUnknown() {

        return status == Status.UNKNOWN;
    }
}