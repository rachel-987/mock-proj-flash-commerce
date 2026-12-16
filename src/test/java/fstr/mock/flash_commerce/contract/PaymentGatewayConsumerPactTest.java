package fstr.mock.flash_commerce.contract;

import au.com.dius.pact.consumer.MockServer;
import au.com.dius.pact.consumer.dsl.PactDslJsonBody;
import au.com.dius.pact.consumer.dsl.PactDslWithProvider;
import au.com.dius.pact.consumer.junit5.PactConsumerTestExt;
import au.com.dius.pact.consumer.junit5.PactTestFor;
import au.com.dius.pact.core.model.PactSpecVersion;
import au.com.dius.pact.core.model.RequestResponsePact;
import au.com.dius.pact.core.model.annotations.Pact;
import fstr.mock.flash_commerce.payment.application.port.out.PaymentGatewayRequest;
import fstr.mock.flash_commerce.payment.infrastructure.gateway.HttpPaymentGatewayAdapter;
import fstr.mock.flash_commerce.payment.infrastructure.gateway.PaymentGatewayConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Tests the real outbound adapter, not a duplicate HTTP client. */
@ExtendWith(PactConsumerTestExt.class)
@PactTestFor(providerName = "MockPaymentGateway", pactVersion = PactSpecVersion.V3)
class PaymentGatewayConsumerPactTest {
    private static final UUID PAYMENT = UUID.fromString("12345678-1234-1234-1234-123456789001");
    private static final UUID ORDER = UUID.fromString("12345678-1234-1234-1234-123456789002");
    private static final String KEY = "pact-payment:" + ORDER;

    @Pact(consumer = "FlashCommerce")
    public RequestResponsePact successfulCharge(PactDslWithProvider builder) {
        return builder.uponReceiving("a successful VND payment charge")
                .path("/payments")
                .method("POST")
                .headers(Map.of("Content-Type", "application/json", "Idempotency-Key", KEY))
                .body("""
                        {"paymentId":"%s","orderId":"%s","amount":12000000,"currency":"VND"}
                        """.formatted(PAYMENT, ORDER))
                .willRespondWith()
                .status(200)
                .headers(Map.of("Content-Type", "application/json"))
                // Status is exact; transaction IDs vary between executions.
                .body(new PactDslJsonBody()
                        .stringValue("status", "SUCCEEDED")
                        .stringMatcher("transactionId", "GW-.+", "GW-example")
                        .nullValue("reason"))
                .toPact();
    }

    @Test
    @PactTestFor(pactMethod = "successfulCharge")
    void shouldChargeUsingActualHttpAdapter(MockServer mockServer) {
        var client = new PaymentGatewayConfiguration().paymentRestClient(
                mockServer.getUrl(), Duration.ofSeconds(1), Duration.ofSeconds(2));
        var adapter = new HttpPaymentGatewayAdapter(client);
        var result = adapter.charge(new PaymentGatewayRequest(
                PAYMENT, ORDER, new BigDecimal("12000000"), "VND", KEY));
        assertTrue(result.isSucceeded());
        assertEquals("GW-example", result.transactionId());
        assertNull(result.reason());
        System.out.println("PACT CONSUMER: real adapter successfully consumed contract");
    }
}
