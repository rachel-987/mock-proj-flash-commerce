package fstr.mock.flash_commerce.payment.infrastructure.gateway;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import fstr.mock.flash_commerce.payment.application.port.out.PaymentGatewayRequest;
import fstr.mock.flash_commerce.payment.application.port.out.PaymentGatewayResult;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Real HTTP adapter + local HTTP server + real Resilience4j state machine.
 * No database, Kafka, Spring context or external gateway process is needed.
 */
class ResilientPaymentGatewayTest {
    private enum Mode { UNAVAILABLE, SUCCESS, DECLINED, NOT_FOUND }

    private HttpServer server;
    private ResilientPaymentGateway gateway;
    private final AtomicInteger requests = new AtomicInteger();
    private volatile Mode mode;

    @BeforeEach
    void setUp() throws IOException {
        mode = Mode.UNAVAILABLE;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/payments", this::respond);
        server.start();
        var client = new PaymentGatewayConfiguration().paymentRestClient(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                Duration.ofSeconds(1), Duration.ofSeconds(2));
        gateway = new ResilientPaymentGateway(new HttpPaymentGatewayAdapter(client),
                Duration.ofSeconds(2));
    }

    @AfterEach
    void tearDown() {
        if (server != null) server.stop(0);
    }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            requests.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            int status = switch (mode) {
                case UNAVAILABLE -> 503;
                case NOT_FOUND -> 404;
                default -> 200;
            };
            String json = switch (mode) {
                case SUCCESS -> """
                        {"status":"SUCCEEDED","transactionId":"GW-123","reason":null}
                        """;
                case DECLINED -> """
                        {"status":"FAILED","transactionId":null,"reason":"INSUFFICIENT_FUNDS"}
                        """;
                default -> "{}";
            };
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private PaymentGatewayRequest request() {
        UUID orderId = UUID.randomUUID();
        return new PaymentGatewayRequest(UUID.randomUUID(), orderId,
                new BigDecimal("12000000"), "VND", "payment:" + orderId);
    }

    @Test
    void shouldOpenAndRejectCallsThenRecoverThroughHalfOpen() throws Exception {
        // Four technical failures fill the count-based window.
        for (int i = 0; i < 4; i++) {
            assertEquals("GATEWAY_HTTP_503", gateway.charge(request()).reason());
        }
        assertEquals(CircuitBreaker.State.OPEN, gateway.circuitBreaker().getState());
        assertEquals(4, requests.get());

        // Verify that an ordinary OPEN breaker blocks the next HTTP call.
        long start = System.nanoTime();
        var blocked = gateway.charge(request());
        double elapsedMs = (System.nanoTime() - start) / 1_000_000.0;
        assertTrue(blocked.isUnknown());
        assertEquals("GATEWAY_CIRCUIT_OPEN", blocked.reason());
        assertEquals(4, requests.get(), "Blocked call must not reach HTTP server");
        System.out.printf("CIRCUIT OPEN: HTTP calls=4, blocked=1, fallback=UNKNOWN, duration=%.3f ms%n", elapsedMs);

        // The first real lookup after the waiting period triggers HALF_OPEN.
        // No manual state transitions are used.
        mode = Mode.SUCCESS;
        Thread.sleep(2100);
        assertTrue(gateway.findByIdempotencyKey("payment:existing").isSucceeded());
        assertEquals(CircuitBreaker.State.HALF_OPEN, gateway.circuitBreaker().getState());
        assertTrue(gateway.findByIdempotencyKey("payment:existing").isSucceeded());
        assertEquals(CircuitBreaker.State.CLOSED, gateway.circuitBreaker().getState());
        assertEquals(6, requests.get());
        System.out.println("CIRCUIT RECOVERY: OPEN -> HALF_OPEN -> CLOSED; successful lookup probes=2");
    }

    @Test
    void shouldNotCountBusinessDeclinesAsTechnicalFailures() {
        mode = Mode.DECLINED;
        for (int i = 0; i < 6; i++) {
            PaymentGatewayResult result = gateway.charge(request());
            assertTrue(result.isFailed());
            assertEquals("INSUFFICIENT_FUNDS", result.reason());
        }
        assertEquals(CircuitBreaker.State.CLOSED, gateway.circuitBreaker().getState());
        assertEquals(0, gateway.circuitBreaker().getMetrics().getNumberOfFailedCalls());
        assertEquals(6, requests.get());
        System.out.println("BUSINESS DECLINES: 6; technical failures=0; circuit=CLOSED");
    }

    @Test
    void shouldKeepMissingLookupUnknownWithoutOpeningCircuit() {
        mode = Mode.NOT_FOUND;
        for (int i = 0; i < 6; i++) {
            var result = gateway.findByIdempotencyKey("payment:missing");
            assertTrue(result.isUnknown());
            assertEquals("GATEWAY_TRANSACTION_NOT_FOUND", result.reason());
        }
        assertEquals(CircuitBreaker.State.CLOSED, gateway.circuitBreaker().getState());
        assertEquals(0, gateway.circuitBreaker().getMetrics().getNumberOfFailedCalls());
        assertEquals(6, requests.get());
        System.out.println("LOOKUP 404: 6; result=UNKNOWN; circuit=CLOSED");
    }
}
