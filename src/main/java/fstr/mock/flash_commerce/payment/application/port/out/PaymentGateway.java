package fstr.mock.flash_commerce.payment.application.port.out;

/**
 * Output port for external payment operations.
 * <p>
 * The application layer does not know whether
 * the provider uses HTTP, gRPC or another protocol.
 */
public interface PaymentGateway {

    /**
     * Submit a payment charge using a stable
     * idempotency key.
     */
    PaymentGatewayResult charge(PaymentGatewayRequest request);

    /**
     * Query the previously submitted payment
     * without initiating another charge.
     */
    PaymentGatewayResult findByIdempotencyKey(String idempotencyKey);
}