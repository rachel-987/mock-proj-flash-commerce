package fstr.mock.flash_commerce.payment.infrastructure.gateway;

import fstr.mock.flash_commerce.payment.application.port.out.PaymentGateway;
import fstr.mock.flash_commerce.payment.application.port.out.PaymentGatewayRequest;
import fstr.mock.flash_commerce.payment.application.port.out.PaymentGatewayResult;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Qualifier;

import org.springframework.http.MediaType;

import org.springframework.stereotype.Component;

import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * HTTP implementation of PaymentGateway.
 * <p>
 * Responsibilities:
 * <p>
 * 1. Convert internal request to HTTP contract.
 * 2. Forward a stable idempotency key.
 * 3. Parse gateway responses.
 * 4. Classify technical failures as UNKNOWN.
 * 5. Query previously submitted transactions.
 * <p>
 * No database transaction or business state mutation
 * should be performed in this adapter.
 */
@Component
public class HttpPaymentGatewayAdapter implements PaymentGateway {

    private static final Logger log = LoggerFactory.getLogger(HttpPaymentGatewayAdapter.class);

    private static final String IDEMPOTENCY_HEADER = "Idempotency-Key";

    private final RestClient restClient;

    public HttpPaymentGatewayAdapter(

            @Qualifier("paymentRestClient") RestClient restClient

    ) {

        this.restClient = restClient;
    }

    // ================================================
    // CHARGE PAYMENT
    // ================================================

    @Override
    public PaymentGatewayResult charge(PaymentGatewayRequest request) {

        ChargeRequest body = new ChargeRequest(

                request.paymentId(),

                request.orderId(),

                request.amount(),

                request.currency());

        try {

            GatewayResponse response = restClient.post()

                    .uri("/payments")

                    .contentType(MediaType.APPLICATION_JSON)

                    .accept(MediaType.APPLICATION_JSON)

                    .header(IDEMPOTENCY_HEADER, request.idempotencyKey())

                    .body(body)

                    .retrieve()

                    .body(GatewayResponse.class);

            return mapResponse(response);

        } catch (ResourceAccessException ex) {

            // The gateway may have processed the charge
            // even though the response was not received.
            log.warn("Payment gateway communication failure. " + "paymentId={}", request.paymentId(), ex);

            return PaymentGatewayResult.unknown("GATEWAY_COMMUNICATION_ERROR");

        } catch (RestClientResponseException ex) {

            log.warn("Payment gateway HTTP error. " + "paymentId={}, status={}", request.paymentId(), ex.getStatusCode());

            return PaymentGatewayResult.unknown("GATEWAY_HTTP_" + ex.getStatusCode().value());

        } catch (RestClientException ex) {

            log.warn("Invalid payment gateway response. " + "paymentId={}", request.paymentId(), ex);

            return PaymentGatewayResult.unknown("INVALID_GATEWAY_RESPONSE");
        }
    }

    // ================================================
    // RECONCILIATION
    // ================================================

    @Override
    public PaymentGatewayResult findByIdempotencyKey(String idempotencyKey) {

        if (idempotencyKey == null || idempotencyKey.isBlank()) {

            throw new IllegalArgumentException("Idempotency key is required");
        }

        try {

            GatewayResponse response = restClient

                    .get()

                    .uri("/payments/status")

                    .accept(MediaType.APPLICATION_JSON)

                    .header(IDEMPOTENCY_HEADER, idempotencyKey)

                    .retrieve()

                    .body(GatewayResponse.class);

            return mapResponse(response);

        } catch (RestClientResponseException ex) {

            if (ex.getStatusCode().value() == 404) {

                // Not found does not prove that a previously
                // submitted charge can never complete.
                return PaymentGatewayResult.unknown("GATEWAY_TRANSACTION_NOT_FOUND");
            }

            return PaymentGatewayResult.unknown("GATEWAY_HTTP_" + ex.getStatusCode().value());

        } catch (ResourceAccessException ex) {

            log.warn("Payment reconciliation communication error", ex);

            return PaymentGatewayResult.unknown("GATEWAY_COMMUNICATION_ERROR");

        } catch (RestClientException ex) {

            return PaymentGatewayResult.unknown("INVALID_GATEWAY_RESPONSE");
        }
    }

    // ================================================
    // RESPONSE MAPPING
    // ================================================

    private PaymentGatewayResult mapResponse(GatewayResponse response) {

        if (response == null || response.status() == null) {

            return PaymentGatewayResult.unknown("INVALID_GATEWAY_RESPONSE");
        }

        try {

            return switch (response.status()) {

                case "SUCCEEDED" -> PaymentGatewayResult.succeeded(response.transactionId());

                case "FAILED" -> PaymentGatewayResult.failed(response.reason());

                case "UNKNOWN" -> PaymentGatewayResult.unknown(response.reason());

                default -> PaymentGatewayResult.unknown("UNRECOGNIZED_GATEWAY_STATUS");
            };

        } catch (IllegalArgumentException ex) {

            log.warn("Gateway returned an inconsistent payment result");

            return PaymentGatewayResult.unknown("INVALID_GATEWAY_RESPONSE");
        }
    }

    // ================================================
    // HTTP CONTRACT DTOs
    // ================================================

    /**
     * Transport-specific request body.
     * <p>
     * The idempotency key is transmitted in an HTTP
     * header instead of duplicating it in the body.
     */
    private record ChargeRequest(

            UUID paymentId,

            UUID orderId,

            BigDecimal amount,

            String currency

    ) {
    }

    /**
     * Raw response received from the provider.
     * <p>
     * Do not directly map external data into
     * the Payment domain aggregate.
     */
    private record GatewayResponse(

            String status,

            String transactionId,

            String reason

    ) {
    }
}
