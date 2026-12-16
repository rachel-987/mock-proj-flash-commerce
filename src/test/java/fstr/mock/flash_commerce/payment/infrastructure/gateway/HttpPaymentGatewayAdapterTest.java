package fstr.mock.flash_commerce.payment.infrastructure.gateway;

import fstr.mock.flash_commerce.payment.application.port.out.PaymentGateway;
import fstr.mock.flash_commerce.payment.application.port.out.PaymentGatewayRequest;
import fstr.mock.flash_commerce.payment.application.port.out.PaymentGatewayResult;

import fstr.mock.flash_commerce.payment.infrastructure.gateway.PaymentGatewayConfiguration;
import fstr.mock.flash_commerce.payment.infrastructure.gateway.HttpPaymentGatewayAdapter;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.web.client.RestClient;

import java.io.IOException;

import java.math.BigDecimal;

import java.net.InetSocketAddress;

import java.nio.charset.StandardCharsets;

import java.time.Duration;

import java.util.UUID;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * HTTP integration tests for PaymentGateway adapter.
 * <p>
 * Uses a real local HTTP server on a random port.
 * No Spring ApplicationContext or database required.
 */
class HttpPaymentGatewayAdapterTest {

    private HttpServer server;

    private ExecutorService executor;

    private PaymentGateway gateway;

    private PaymentGatewayRequest request;

    private AtomicReference<HttpHandler> chargeHandler;

    private AtomicReference<HttpHandler> lookupHandler;

    private static final String SUCCESS_RESPONSE = """
            {
                "status": "SUCCEEDED",
                "transactionId": "GW-TXN-001",
                "reason": null
            }
            """;

    private static final String FAILED_RESPONSE = """
            {
                "status": "FAILED",
                "transactionId": null,
                "reason": "INSUFFICIENT_FUNDS"
            }
            """;

    // ================================================
    // SETUP
    // ================================================

    @BeforeEach
    void setUp() throws IOException {

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);

        executor = Executors.newCachedThreadPool();

        server.setExecutor(executor);

        chargeHandler = new AtomicReference<>(exchange -> respond(exchange, 200, SUCCESS_RESPONSE));

        lookupHandler = new AtomicReference<>(exchange -> respond(exchange, 200, SUCCESS_RESPONSE));

        server.createContext("/payments/status", exchange -> lookupHandler.get().handle(exchange));

        server.createContext("/payments", exchange -> chargeHandler.get().handle(exchange));

        server.start();

        gateway = createGateway(Duration.ofSeconds(3));

        UUID orderId = UUID.randomUUID();

        request = new PaymentGatewayRequest(UUID.randomUUID(), orderId, new BigDecimal("12000000"), "VND", "payment:" + orderId);
    }

    private PaymentGateway createGateway(Duration readTimeout) {

        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

        RestClient restClient = new PaymentGatewayConfiguration().paymentRestClient(baseUrl, Duration.ofSeconds(1), readTimeout);

        return new HttpPaymentGatewayAdapter(restClient);
    }

    @AfterEach
    void tearDown() throws InterruptedException {

        if (server != null) {

            server.stop(0);
        }

        if (executor != null) {

            executor.shutdownNow();

            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    // ================================================
    // HTTP RESPONSE HELPER
    // ================================================

    private static void respond(HttpExchange exchange, int statusCode, String responseBody) throws IOException {

        byte[] payload = responseBody.getBytes(StandardCharsets.UTF_8);

        try (exchange) {

            // Consume the request body before
            // sending a response.
            exchange.getRequestBody().readAllBytes();

            exchange.getResponseHeaders().set("Content-Type", "application/json");

            exchange.sendResponseHeaders(statusCode, payload.length);

            exchange.getResponseBody().write(payload);
        }
    }

    // ================================================
    // GROUP 1: BUSINESS RESULTS
    // ================================================

    /**
     * TC01 - Successful charge.
     */
    @Test
    void shouldReturnSuccessfulPayment() {

        PaymentGatewayResult result = gateway.charge(request);

        assertTrue(result.isSucceeded());

        assertEquals("GW-TXN-001", result.transactionId());

        assertNull(result.reason());
    }

    /**
     * TC02 - Confirmed business decline.
     */
    @Test
    void shouldReturnConfirmedPaymentFailure() {

        chargeHandler.set(exchange -> respond(exchange, 200, FAILED_RESPONSE));

        PaymentGatewayResult result = gateway.charge(request);

        assertTrue(result.isFailed());

        assertEquals("INSUFFICIENT_FUNDS", result.reason());

        assertNull(result.transactionId());
    }

    /**
     * TC03 - Verify HTTP request contract.
     */
    @Test
    void shouldSendCorrectHttpRequest() {

        AtomicReference<String> capturedMethod = new AtomicReference<>();

        AtomicReference<String> capturedKey = new AtomicReference<>();

        AtomicReference<String> capturedBody = new AtomicReference<>();

        chargeHandler.set(exchange -> {

            capturedMethod.set(exchange.getRequestMethod());

            capturedKey.set(exchange.getRequestHeaders().getFirst("Idempotency-Key"));

            capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));

            respond(exchange, 200, SUCCESS_RESPONSE);
        });

        PaymentGatewayResult result = gateway.charge(request);

        assertTrue(result.isSucceeded());

        assertAll(

                () -> assertEquals("POST", capturedMethod.get()),

                () -> assertEquals(request.idempotencyKey(), capturedKey.get()),

                () -> assertTrue(capturedBody.get().contains(request.paymentId().toString())),

                () -> assertTrue(capturedBody.get().contains(request.orderId().toString())),

                () -> assertTrue(capturedBody.get().contains("12000000")),

                () -> assertTrue(capturedBody.get().contains("VND")),

                () -> assertFalse(capturedBody.get().contains("idempotencyKey")));
    }

    // ================================================
    // GROUP 2: TECHNICAL FAILURES
    // ================================================

    /**
     * TC04 - HTTP 500 is an uncertain outcome.
     */
    @Test
    void shouldReturnUnknownForHttp500() {

        chargeHandler.set(exchange -> respond(exchange, 500, """
                {"error":"INTERNAL_SERVER_ERROR"}
                """));

        PaymentGatewayResult result = gateway.charge(request);

        assertTrue(result.isUnknown());

        assertEquals("GATEWAY_HTTP_500", result.reason());
    }

    /**
     * TC05 - HTTP 503 is an uncertain outcome.
     */
    @Test
    void shouldReturnUnknownForHttp503() {

        chargeHandler.set(exchange -> respond(exchange, 503, """
                {"error":"SERVICE_UNAVAILABLE"}
                """));

        PaymentGatewayResult result = gateway.charge(request);

        assertTrue(result.isUnknown());

        assertEquals("GATEWAY_HTTP_503", result.reason());
    }

    /**
     * TC06 - Idempotency conflict must not
     * be interpreted as a confirmed payment decline.
     */
    @Test
    void shouldReturnUnknownForHttp409() {

        chargeHandler.set(exchange -> respond(exchange, 409, """
                {"error":"IDEMPOTENCY_KEY_CONFLICT"}
                """));

        PaymentGatewayResult result = gateway.charge(request);

        assertTrue(result.isUnknown());

        assertEquals("GATEWAY_HTTP_409", result.reason());
    }

    /**
     * TC07 - Unknown external status.
     */
    @Test
    void shouldRejectUnrecognizedGatewayStatus() {

        chargeHandler.set(exchange -> respond(exchange, 200, """
                {
                    "status": "UNSUPPORTED",
                    "transactionId": null,
                    "reason": null
                }
                """));

        PaymentGatewayResult result = gateway.charge(request);

        assertTrue(result.isUnknown());

        assertEquals("UNRECOGNIZED_GATEWAY_STATUS", result.reason());
    }

    /**
     * TC08 - Success without transaction ID
     * violates the gateway contract.
     */
    @Test
    void shouldRejectSuccessWithoutTransactionId() {

        chargeHandler.set(exchange -> respond(exchange, 200, """
                {
                    "status": "SUCCEEDED",
                    "transactionId": null,
                    "reason": null
                }
                """));

        PaymentGatewayResult result = gateway.charge(request);

        assertTrue(result.isUnknown());

        assertEquals("INVALID_GATEWAY_RESPONSE", result.reason());
    }

    /**
     * TC09 - Malformed JSON response.
     */
    @Test
    void shouldHandleMalformedJson() {

        chargeHandler.set(exchange -> respond(exchange, 200, "{ invalid json "));

        PaymentGatewayResult result = gateway.charge(request);

        assertTrue(result.isUnknown());
    }

    /**
     * TC10 - Read timeout.
     */
    @Test
    void shouldReturnUnknownAfterReadTimeout() {

        gateway = createGateway(Duration.ofMillis(500));

        chargeHandler.set(exchange -> {

            try {

                Thread.sleep(2000);

                respond(exchange, 200, SUCCESS_RESPONSE);

            } catch (InterruptedException ex) {

                Thread.currentThread().interrupt();

                exchange.close();

            } catch (IOException ex) {

                // Expected if the client
                // has closed the connection.
                exchange.close();
            }
        });

        long start = System.nanoTime();

        PaymentGatewayResult result = gateway.charge(request);

        double durationMs = (System.nanoTime() - start) / 1_000_000.0;

        assertTrue(result.isUnknown());

        assertEquals("GATEWAY_COMMUNICATION_ERROR", result.reason());

        System.out.println("""
                
                ========================================
                    GATEWAY READ TIMEOUT TEST
                ========================================
                Configured timeout : 500 ms
                Server delay       : 2000 ms
                Actual duration    : %.2f ms
                Payment outcome    : %s
                Confirmed failure  : false
                ========================================
                """.formatted(durationMs, result.status()));
    }

    // ================================================
    // GROUP 3: RECONCILIATION
    // ================================================

    /**
     * TC11 - Query existing successful payment.
     */
    @Test
    void shouldReconcileSuccessfulPayment() {

        PaymentGatewayResult result = gateway.findByIdempotencyKey(request.idempotencyKey());

        assertTrue(result.isSucceeded());

        assertEquals("GW-TXN-001", result.transactionId());
    }

    /**
     * TC12 - Missing transaction remains uncertain.
     */
    @Test
    void shouldReturnUnknownWhenTransactionNotFound() {

        lookupHandler.set(exchange -> respond(exchange, 404, """
                {"error":"TRANSACTION_NOT_FOUND"}
                """));

        PaymentGatewayResult result = gateway.findByIdempotencyKey(request.idempotencyKey());

        assertTrue(result.isUnknown());

        assertEquals("GATEWAY_TRANSACTION_NOT_FOUND", result.reason());
    }

    /**
     * TC13 - Reconciliation must not
     * trigger another payment charge.
     */
    @Test
    void shouldReconcileWithoutSubmittingAnotherCharge() {

        AtomicInteger chargeCalls = new AtomicInteger();

        AtomicInteger lookupCalls = new AtomicInteger();

        AtomicReference<String> lookupKey = new AtomicReference<>();

        AtomicReference<String> lookupMethod = new AtomicReference<>();

        chargeHandler.set(exchange -> {

            chargeCalls.incrementAndGet();

            respond(exchange, 200, SUCCESS_RESPONSE);
        });

        lookupHandler.set(exchange -> {

            lookupCalls.incrementAndGet();

            lookupKey.set(exchange.getRequestHeaders().getFirst("Idempotency-Key"));

            lookupMethod.set(exchange.getRequestMethod());

            respond(exchange, 200, SUCCESS_RESPONSE);
        });

        PaymentGatewayResult result = gateway.findByIdempotencyKey(request.idempotencyKey());

        assertTrue(result.isSucceeded());

        assertEquals(0, chargeCalls.get());

        assertEquals(1, lookupCalls.get());

        assertEquals("GET", lookupMethod.get());

        assertEquals(request.idempotencyKey(), lookupKey.get());
    }

    /**
     * TC14 - Gateway completes a charge but the
     * response arrives after the client timeout.
     * <p>
     * Reconciliation discovers the actual result.
     */
    @Test
    void shouldRecoverPaymentOutcomeAfterTimeout() {

        gateway = createGateway(Duration.ofMillis(800));

        AtomicInteger actualCharges = new AtomicInteger();

        AtomicReference<String> recordedTransaction = new AtomicReference<>();

        chargeHandler.set(exchange -> {

            actualCharges.incrementAndGet();

            recordedTransaction.set(SUCCESS_RESPONSE);

            try {

                Thread.sleep(3000);

                respond(exchange, 200, SUCCESS_RESPONSE);

            } catch (InterruptedException ex) {

                Thread.currentThread().interrupt();

                exchange.close();

            } catch (IOException ex) {

                exchange.close();
            }
        });

        lookupHandler.set(exchange -> {

            String recorded = recordedTransaction.get();

            if (recorded == null) {

                respond(exchange, 404, "{}");

            } else {

                respond(exchange, 200, recorded);
            }
        });

        PaymentGatewayResult initial = gateway.charge(request);

        assertTrue(initial.isUnknown());

        assertEquals(1, actualCharges.get());

        // Use the normal timeout for reconciliation.
        PaymentGateway reconciliationGateway = createGateway(Duration.ofSeconds(3));

        PaymentGatewayResult reconciled = reconciliationGateway.findByIdempotencyKey(request.idempotencyKey());

        assertTrue(reconciled.isSucceeded());

        assertEquals("GW-TXN-001", reconciled.transactionId());

        assertEquals(1, actualCharges.get());

        System.out.println("""
                
                ========================================
                    PAYMENT RECONCILIATION TEST
                ========================================
                Initial response   : %s
                Gateway charges    : %d
                Reconciled outcome : %s
                Transaction ID     : %s
                Additional charge  : false
                ========================================
                """.formatted(initial.status(), actualCharges.get(), reconciled.status(), reconciled.transactionId()));
    }
}
