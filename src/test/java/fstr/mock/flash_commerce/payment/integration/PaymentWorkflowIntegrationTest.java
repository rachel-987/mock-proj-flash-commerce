package fstr.mock.flash_commerce.payment.integration;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import fstr.mock.flash_commerce.catalog.application.dto.CreateProductRequest;
import fstr.mock.flash_commerce.catalog.application.service.ProductService;

import fstr.mock.flash_commerce.flashsale.application.dto.CreateFlashSaleRequest;
import fstr.mock.flash_commerce.flashsale.application.service.FlashSaleService;

import fstr.mock.flash_commerce.inventory.application.dto.CreateInventoryRequest;
import fstr.mock.flash_commerce.inventory.application.service.InventoryService;

import fstr.mock.flash_commerce.order.application.dto.CreateOrderRequest;
import fstr.mock.flash_commerce.order.application.dto.OrderResponse;
import fstr.mock.flash_commerce.order.domain.model.Order;
import fstr.mock.flash_commerce.order.application.service.OrderService;

import fstr.mock.flash_commerce.payment.application.dto.PaymentResponse;
import fstr.mock.flash_commerce.payment.domain.model.Payment;
import fstr.mock.flash_commerce.payment.domain.model.PaymentStatus;
import fstr.mock.flash_commerce.payment.application.port.out.PaymentRepository;
import fstr.mock.flash_commerce.payment.application.service.PaymentService;

import fstr.mock.flash_commerce.shared.MutableClock;
import fstr.mock.flash_commerce.shared.messaging.application.event.EventEnvelope;
import fstr.mock.flash_commerce.shared.messaging.outbox.domain.model.OutboxEvent;
import fstr.mock.flash_commerce.shared.messaging.outbox.domain.model.OutboxStatus;
import fstr.mock.flash_commerce.shared.messaging.outbox.application.port.out.OutboxRepository;
import fstr.mock.flash_commerce.shared.messaging.outbox.application.service.OutboxService;

import org.springframework.jdbc.core.JdbcTemplate;

import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;

import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;


import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import org.springframework.dao.DataIntegrityViolationException;


import java.io.IOException;

import java.math.BigDecimal;

import java.net.InetSocketAddress;

import java.nio.charset.StandardCharsets;

import java.time.Instant;
import java.time.ZoneOffset;

import java.util.ArrayList;
import java.util.Map;
import java.util.Set;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end integration tests for the payment workflow.
 * <p>
 * Integration boundaries:
 * <p>
 * 1. Real PostgreSQL database.
 * 2. Real Spring-managed transactions.
 * 3. Real payment, order and inventory application services.
 * 4. Real HTTP payment gateway adapter.
 * 5. Simulated external payment provider.
 * 6. Real transactional outbox persistence.
 * <p>
 * Kafka is intentionally disabled because recording an
 * outgoing event must not depend on broker availability.
 * <p>
 * These tests verify business consistency across the
 * payment lifecycle, including transaction failures,
 * duplicate requests and reconciliation.
 */
@SpringBootTest(properties = {"app.payment.processing.enabled=true", "app.scheduling.enabled=false", "app.messaging.kafka.enabled=false", "app.messaging.kafka.lab.enabled=false", "app.cache.product.invalidation.enabled=false", "app.order.payment-timeout=15m", "spring.jpa.show-sql=false", "logging.level.org.hibernate.SQL=OFF"})
@Import(PaymentWorkflowIntegrationTest.ClockConfig.class)
class PaymentWorkflowIntegrationTest {

    // =====================================================
    // TEST CONSTANTS
    // =====================================================

    private static final Instant NOW = Instant.parse("2026-12-20T04:00:00Z");

    private static final Instant START = NOW.plusSeconds(3600);

    private static final Instant END = START.plusSeconds(3600);

    private static final BigDecimal ORIGINAL_PRICE = new BigDecimal("18000000");

    private static final BigDecimal SALE_PRICE = new BigDecimal("12000000");

    private static final long INITIAL_STOCK = 100L;

    private static final long FLASH_SALE_QUANTITY = 50L;

    private static final String PAYMENT_TOPIC = "flashcommerce.payment.events.v1";

    // =====================================================
    // APPLICATION SERVICES
    // =====================================================

    @Autowired
    private ProductService productService;

    @Autowired
    private InventoryService inventoryService;

    @Autowired
    private FlashSaleService flashSaleService;

    @Autowired
    private OrderService orderService;

    @Autowired
    private PaymentService paymentService;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private OutboxRepository outboxRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private MutableClock clock;

    /**
     * Wrap the real outbox service with a Mockito spy.
     * <p>
     * Most tests execute the actual implementation.
     * Selected tests inject a failure at the outbox
     * persistence boundary.
     */
    @MockitoSpyBean
    private OutboxService outboxService;

    /**
     * Track only orders created by the current test.
     * <p>
     * The project currently uses a shared local database,
     * so cleanup must never delete unrelated outbox events.
     */
    private final List<UUID> createdOrderIds = new ArrayList<>();

    // =====================================================
    // MUTABLE CLOCK
    // =====================================================

    @TestConfiguration
    static class ClockConfig {

        @Bean
        @Primary
        MutableClock testClock() {

            return new MutableClock(NOW, ZoneOffset.UTC);
        }
    }

    // =====================================================
    // MOCK EXTERNAL PAYMENT GATEWAY
    // =====================================================

    private enum GatewayMode {

        SUCCESS,

        DECLINED,

        TIMEOUT,

        ERROR
    }

    private static volatile GatewayMode gatewayMode = GatewayMode.SUCCESS;

    private static HttpServer gatewayServer;

    private static ExecutorService gatewayExecutor;

    private static final AtomicInteger chargeRequests = new AtomicInteger();

    private static final AtomicInteger lookupRequests = new AtomicInteger();

    /**
     * Store definitive gateway outcomes by idempotency key.
     * <p>
     * This represents the external provider's durable
     * transaction lookup capability for the test.
     * <p>
     * The implementation uses in-memory storage only.
     */
    private static final Map<String, String> gatewayTransactions = new ConcurrentHashMap<>();

    /**
     * Start a real HTTP server on a random port.
     * <p>
     * DynamicPropertySource overrides the application
     * gateway URL before Spring creates the RestClient.
     */
    @DynamicPropertySource
    static void configureGateway(DynamicPropertyRegistry registry) {

        startGatewayServer();

        registry.add("app.payment.gateway.base-url", () -> "http://127.0.0.1:" + gatewayServer.getAddress().getPort());

        registry.add("app.payment.gateway.connect-timeout", () -> "1s");

        registry.add("app.payment.gateway.read-timeout", () -> "1s");
    }

    private static synchronized void startGatewayServer() {

        if (gatewayServer != null) {

            return;
        }

        try {

            gatewayServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);

            // Multiple HTTP requests must be handled
            // independently during timeout and concurrency tests.
            gatewayExecutor = Executors.newCachedThreadPool();

            gatewayServer.setExecutor(gatewayExecutor);

            gatewayServer.createContext("/payments/status", PaymentWorkflowIntegrationTest::handleLookup);

            gatewayServer.createContext("/payments", PaymentWorkflowIntegrationTest::handleCharge);

            gatewayServer.start();

        } catch (IOException ex) {

            throw new IllegalStateException("Unable to start mock payment gateway", ex);
        }
    }

    /**
     * Simulate the external payment provider's charge endpoint.
     */
    private static void handleCharge(HttpExchange exchange) throws IOException {

        try {

            if (!"POST".equals(exchange.getRequestMethod())) {

                writeResponse(exchange, 405, "{}");

                return;
            }

            chargeRequests.incrementAndGet();

            // Consume the request body before sending a response.
            exchange.getRequestBody().readAllBytes();

            String idempotencyKey = exchange.getRequestHeaders().getFirst("Idempotency-Key");

            if (idempotencyKey == null || idempotencyKey.isBlank()) {

                writeResponse(exchange, 400, """
                        {"reason":"MISSING_IDEMPOTENCY_KEY"}
                        """);

                return;
            }

            // Return the original result for a repeated
            // request carrying the same idempotency key.
            String existingResult = gatewayTransactions.get(idempotencyKey);

            if (existingResult != null) {

                writeResponse(exchange, 200, existingResult);

                return;
            }

            // Capture the mode for this request.
            // Other tests may change the global mode later.
            GatewayMode currentMode = gatewayMode;

            if (currentMode == GatewayMode.ERROR) {

                // Technical failure occurs before the
                // provider records a definitive outcome.
                writeResponse(exchange, 503, """
                        {"reason":"SERVICE_UNAVAILABLE"}
                        """);

                return;
            }

            String responseBody;

            if (currentMode == GatewayMode.DECLINED) {

                responseBody = """
                        {
                          "status": "FAILED",
                          "transactionId": null,
                          "reason": "INSUFFICIENT_FUNDS"
                        }
                        """;

            } else {

                responseBody = """
                        {
                          "status": "SUCCEEDED",
                          "transactionId": "%s",
                          "reason": null
                        }
                        """.formatted("GW-" + UUID.randomUUID());
            }

            // Atomically store one definitive result for
            // the provider's idempotency key.
            String previousResult = gatewayTransactions.putIfAbsent(idempotencyKey, responseBody);

            if (previousResult != null) {

                responseBody = previousResult;
            }

            if (currentMode == GatewayMode.TIMEOUT) {

                // IMPORTANT:
                // The gateway has already recorded a successful
                // charge before the HTTP response is delayed.
                //
                // The application will see UNKNOWN because
                // its read timeout is configured to one second.
                //
                // Reconciliation can later recover the actual
                // successful payment using the same key.
                try {

                    Thread.sleep(3000L);

                } catch (InterruptedException ex) {

                    Thread.currentThread().interrupt();

                    return;
                }
            }

            try {

                writeResponse(exchange, 200, responseBody);

            } catch (IOException ex) {

                // During the timeout test, the client may
                // disconnect before receiving the response.
                //
                // Do not remove the recorded transaction:
                // the external financial operation already
                // completed successfully.
                if (currentMode != GatewayMode.TIMEOUT) {

                    throw ex;
                }
            }

        } finally {

            exchange.close();
        }
    }

    /**
     * Simulate the provider's transaction status endpoint.
     * <p>
     * Looking up a payment must not initiate a new charge.
     */
    private static void handleLookup(HttpExchange exchange) throws IOException {

        try {

            if (!"GET".equals(exchange.getRequestMethod())) {

                writeResponse(exchange, 405, "{}");

                return;
            }

            lookupRequests.incrementAndGet();

            String idempotencyKey = exchange.getRequestHeaders().getFirst("Idempotency-Key");

            String responseBody = idempotencyKey == null ? null : gatewayTransactions.get(idempotencyKey);

            if (responseBody == null) {

                // A missing provider transaction does not
                // prove that a payment can never succeed.
                writeResponse(exchange, 404, """
                        {"reason":"TRANSACTION_NOT_FOUND"}
                        """);

                return;
            }

            writeResponse(exchange, 200, responseBody);

        } finally {

            exchange.close();
        }
    }

    private static void writeResponse(HttpExchange exchange, int statusCode, String body) throws IOException {

        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);

        exchange.getResponseHeaders().set("Content-Type", "application/json");

        exchange.sendResponseHeaders(statusCode, bytes.length);

        try (var output = exchange.getResponseBody()) {

            output.write(bytes);
        }
    }

    // =====================================================
    // TEST LIFECYCLE
    // =====================================================

    @BeforeEach
    void setUp() {

        clock.setInstant(NOW);

        gatewayMode = GatewayMode.SUCCESS;

        chargeRequests.set(0);

        lookupRequests.set(0);

        gatewayTransactions.clear();

        createdOrderIds.clear();
    }

    @AfterEach
    void tearDown() {

        // Delete only events belonging to orders created
        // by this test. Never truncate shared outbox tables.
        for (UUID orderId : createdOrderIds) {

            jdbcTemplate.update("""
                    DELETE FROM outbox_events
                    WHERE aggregate_type = 'Payment'
                      AND aggregate_id = ?
                    """, orderId.toString());
        }
    }

    @AfterAll
    static void stopGatewayServer() {

        if (gatewayServer != null) {

            gatewayServer.stop(0);

            gatewayServer = null;
        }

        if (gatewayExecutor != null) {

            gatewayExecutor.shutdownNow();
        }
    }

    // =====================================================
    // TEST FIXTURE
    // =====================================================

    private record TestData(

            UUID productId,

            UUID flashSaleId,

            OrderResponse order

    ) {

        UUID orderId() {

            return order.id();
        }
    }

    /**
     * Create an isolated flash sale order.
     * <p>
     * Initial inventory:
     * <p>
     * Total stock     = 100
     * Reserved stock  = 1
     * Available stock = 99
     * <p>
     * Initial flash sale:
     * <p>
     * Total quantity     = 50
     * Reserved quantity  = 1
     * Sold quantity      = 0
     * Available quantity = 49
     */
    private TestData createPendingOrder() {

        clock.setInstant(NOW);

        var product = productService.create(new CreateProductRequest("PAY-" + UUID.randomUUID(), "Payment Workflow Test Product", "Transactional outbox integration test", ORIGINAL_PRICE));

        inventoryService.create(new CreateInventoryRequest(product.id(), INITIAL_STOCK));

        var flashSale = flashSaleService.create(new CreateFlashSaleRequest(product.id(), "Payment Workflow Test Campaign", SALE_PRICE, FLASH_SALE_QUANTITY, 1L, START, END));

        flashSaleService.publish(flashSale.id());

        // Move into the active flash sale window.
        clock.setInstant(START.plusSeconds(60));

        var order = orderService.create(new CreateOrderRequest(UUID.randomUUID(), flashSale.id(), 1L), UUID.randomUUID().toString());

        createdOrderIds.add(order.id());

        assertEquals(Order.Status.PENDING_PAYMENT, order.status());

        return new TestData(product.id(), flashSale.id(), order);
    }

    // =====================================================
    // OUTBOX QUERY HELPERS
    // =====================================================

    /**
     * Query events belonging to a single test order.
     * <p>
     * Counting the entire outbox table would make the test
     * dependent on existing records in the local database.
     */
    private List<UUID> findOutboxIds(UUID orderId) {

        return jdbcTemplate.query("""
                SELECT id
                FROM outbox_events
                WHERE aggregate_type = 'Payment'
                  AND aggregate_id = ?
                ORDER BY created_at
                """, (rs, rowNum) -> rs.getObject("id", UUID.class), orderId.toString());
    }

    private long countPaymentEvents(UUID orderId, String eventType) {

        Long count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM outbox_events
                WHERE aggregate_type = 'Payment'
                  AND aggregate_id = ?
                  AND event_type = ?
                """, Long.class, orderId.toString(), eventType);

        return count == null ? 0L : count;
    }

    private OutboxEvent findSingleOutboxEvent(UUID orderId) {

        List<UUID> ids = findOutboxIds(orderId);

        assertEquals(1, ids.size(), "Expected exactly one definitive payment event");

        return outboxRepository.findById(ids.getFirst()).orElseThrow();
    }

    /**
     * Validate common outbox metadata and serialized
     * integration event identity.
     * <p>
     * The event is expected to remain PENDING because
     * the polling publisher is not enabled in this test.
     */
    private OutboxEvent assertPaymentOutbox(PaymentResponse payment, String expectedEventType) {

        OutboxEvent outbox = findSingleOutboxEvent(payment.orderId());

        assertAll(() -> assertEquals("Payment", outbox.getAggregateType()), () -> assertEquals(payment.orderId().toString(), outbox.getAggregateId()), () -> assertEquals(expectedEventType, outbox.getEventType()), () -> assertEquals(1, outbox.getEventVersion()), () -> assertEquals(PAYMENT_TOPIC, outbox.getDestination()), () -> assertEquals(payment.orderId().toString(), outbox.getMessageKey()), () -> assertEquals(OutboxStatus.PENDING, outbox.getStatus()), () -> assertEquals(0, outbox.getAttemptCount()), () -> assertNull(outbox.getPublishedAt()), () -> assertNull(outbox.getLockToken()), () -> assertNull(outbox.getLockedUntil()), () -> assertEquals(Long.valueOf(0L), outbox.getVersion()));

        var event = jsonMapper.readTree(outbox.getPayload());

        var payload = event.path("payload");

        assertAll(() -> assertEquals(outbox.getId().toString(), event.path("eventId").asText()), () -> assertEquals(expectedEventType, event.path("eventType").asText()), () -> assertEquals(1, event.path("eventVersion").intValue()), () -> assertEquals(payment.orderId().toString(), event.path("aggregateId").asText()), () -> assertEquals(payment.id().toString(), payload.path("paymentId").asText()), () -> assertEquals(payment.orderId().toString(), payload.path("orderId").asText()), () -> assertEquals(0, payment.amount().compareTo(payload.path("amount").decimalValue())), () -> assertEquals("VND", payload.path("currency").asText()), () -> assertEquals(payment.updatedAt(), Instant.parse(event.path("occurredAt").asText())));

        if ("PaymentSucceeded".equals(expectedEventType)) {

            assertEquals(payment.gatewayTransactionId(), payload.path("gatewayTransactionId").asText());

            assertEquals(0L, countPaymentEvents(payment.orderId(), "PaymentFailed"));
        }

        if ("PaymentFailed".equals(expectedEventType)) {

            assertEquals(payment.failureReason(), payload.path("failureReason").asText());

            assertEquals(0L, countPaymentEvents(payment.orderId(), "PaymentSucceeded"));
        }

        return outbox;
    }

    // =====================================================
    // BUSINESS STATE ASSERTION HELPERS
    // =====================================================

    /**
     * Verify that inventory and flash sale reservations
     * remain intact while the payment outcome is uncertain.
     */
    private void assertReservationKept(TestData data) {

        var order = orderService.getById(data.orderId());

        var inventory = inventoryService.getByProductId(data.productId());

        var flashSale = flashSaleService.getById(data.flashSaleId());

        assertAll(() -> assertEquals(Order.Status.PAYMENT_PROCESSING, order.status()), () -> assertEquals(100L, inventory.totalStock()), () -> assertEquals(1L, inventory.reservedStock()), () -> assertEquals(99L, inventory.availableStock()), () -> assertEquals(50L, flashSale.totalQuantity()), () -> assertEquals(1L, flashSale.reservedQuantity()), () -> assertEquals(0L, flashSale.soldQuantity()), () -> assertEquals(49L, flashSale.availableQuantity()));
    }

    /**
     * Verify that the successful payment confirms the
     * order, inventory and flash sale reservation once.
     */
    private void assertPaymentConfirmed(TestData data) {

        var order = orderService.getById(data.orderId());

        var inventory = inventoryService.getByProductId(data.productId());

        var flashSale = flashSaleService.getById(data.flashSaleId());

        assertAll(() -> assertEquals(Order.Status.PAID, order.status()), () -> assertNotNull(order.paidAt()), () -> assertEquals(99L, inventory.totalStock()), () -> assertEquals(0L, inventory.reservedStock()), () -> assertEquals(99L, inventory.availableStock()), () -> assertEquals(50L, flashSale.totalQuantity()), () -> assertEquals(0L, flashSale.reservedQuantity()), () -> assertEquals(1L, flashSale.soldQuantity()), () -> assertEquals(49L, flashSale.availableQuantity()));
    }

    /**
     * Verify compensation for a definitive payment failure.
     * <p>
     * Releasing reservations must not reduce total stock.
     */
    private void assertReservationReleased(TestData data) {

        var inventory = inventoryService.getByProductId(data.productId());

        var flashSale = flashSaleService.getById(data.flashSaleId());

        assertAll(() -> assertEquals(100L, inventory.totalStock()), () -> assertEquals(0L, inventory.reservedStock()), () -> assertEquals(100L, inventory.availableStock()), () -> assertEquals(0L, flashSale.reservedQuantity()), () -> assertEquals(0L, flashSale.soldQuantity()), () -> assertEquals(50L, flashSale.availableQuantity()));
    }

    // =====================================================
    // TC01 - SUCCESSFUL PAYMENT
    // =====================================================

    @Test
    void shouldCompleteSuccessfulPaymentWorkflow() {

        TestData data = createPendingOrder();

        gatewayMode = GatewayMode.SUCCESS;

        PaymentResponse payment = paymentService.pay(data.orderId());

        assertEquals(PaymentStatus.SUCCEEDED, payment.status());

        assertNotNull(payment.gatewayTransactionId());

        assertEquals(0, SALE_PRICE.compareTo(payment.amount()));

        // Verify all synchronous business updates.
        assertPaymentConfirmed(data);

        // Verify the outgoing event was recorded
        // in the same payment result transaction.
        OutboxEvent outbox = assertPaymentOutbox(payment, "PaymentSucceeded");

        assertEquals(1, chargeRequests.get());

        assertEquals(0, lookupRequests.get());

        assertEquals(1, gatewayTransactions.size());

        System.out.printf("""
                
                ========================================
                    PAYMENT SUCCESS OUTBOX TEST
                ========================================
                Payment status      : %s
                Order status        : PAID
                Inventory total     : 99
                Inventory reserved  : 0
                Flash sale sold     : 1
                Gateway requests    : %d
                Outbox events       : %d
                Event ID            : %s
                Event type          : %s
                Outbox status       : %s
                Kafka enabled       : false
                ========================================
                %n""", payment.status(), chargeRequests.get(), findOutboxIds(data.orderId()).size(), outbox.getId(), outbox.getEventType(), outbox.getStatus());
    }

    // =====================================================
    // TC02 - DEFINITIVE PAYMENT FAILURE
    // =====================================================

    @Test
    void shouldCancelOrderWhenPaymentIsDeclined() {

        TestData data = createPendingOrder();

        gatewayMode = GatewayMode.DECLINED;

        PaymentResponse payment = paymentService.pay(data.orderId());

        assertEquals(PaymentStatus.FAILED, payment.status());

        assertEquals("INSUFFICIENT_FUNDS", payment.failureReason());

        var order = orderService.getById(data.orderId());

        assertEquals(Order.Status.CANCELLED, order.status());

        // Definitive failure must release reservations.
        assertReservationReleased(data);

        OutboxEvent outbox = assertPaymentOutbox(payment, "PaymentFailed");

        assertEquals(1, chargeRequests.get());

        System.out.printf("""
                
                ========================================
                    PAYMENT FAILURE OUTBOX TEST
                ========================================
                Payment status      : %s
                Order status        : CANCELLED
                Inventory total     : 100
                Inventory reserved  : 0
                Flash sale sold     : 0
                Reservations        : RELEASED
                Outbox events       : %d
                Event type          : %s
                Outbox status       : %s
                ========================================
                %n""", payment.status(), findOutboxIds(data.orderId()).size(), outbox.getEventType(), outbox.getStatus());

    }

    // =====================================================
    // TC03 - TIMEOUT AND RECONCILIATION
    // =====================================================

    @Test
    void shouldReconcileUnknownPaymentAfterGatewayTimeout() {

        TestData data = createPendingOrder();

        gatewayMode = GatewayMode.TIMEOUT;

        PaymentResponse payment = paymentService.pay(data.orderId());

        assertEquals(PaymentStatus.UNKNOWN, payment.status());

        // The provider has charged successfully, but the
        // application does not yet know the final result.
        assertReservationKept(data);

        assertTrue(findOutboxIds(data.orderId()).isEmpty());

        assertEquals(1, gatewayTransactions.size());

        System.out.println("""
                
                ========================================
                    UNKNOWN PAYMENT OUTBOX TEST
                ========================================
                Payment status   : UNKNOWN
                Order status     : PAYMENT_PROCESSING
                Outbox events    : 0
                Reservation kept : true
                ========================================
                """);

        // Reconcile by querying the existing transaction.
        PaymentResponse reconciled = paymentService.reconcile(payment.id());

        assertEquals(PaymentStatus.SUCCEEDED, reconciled.status());

        assertPaymentConfirmed(data);

        OutboxEvent firstEvent = assertPaymentOutbox(reconciled, "PaymentSucceeded");

        // Repeating reconciliation must not emit a
        // second integration event.
        PaymentResponse repeated = paymentService.reconcile(payment.id());

        assertEquals(PaymentStatus.SUCCEEDED, repeated.status());

        OutboxEvent existingEvent = findSingleOutboxEvent(data.orderId());

        assertEquals(firstEvent.getId(), existingEvent.getId());

        assertEquals(1, chargeRequests.get());

        assertEquals(1, lookupRequests.get());

        System.out.println("""
                
                ========================================
                    PAYMENT TIMEOUT RECONCILIATION
                ========================================
                Initial payment status : UNKNOWN
                Final payment status   : SUCCEEDED
                Gateway charges        : 1
                Gateway lookups        : 1
                Outbox events          : 1
                Duplicate events       : 0
                ========================================
                """);

    }

    // =====================================================
    // TC04 - UNRESOLVED GATEWAY ERROR
    // =====================================================

    @Test
    void shouldKeepReservationWhenGatewayOutcomeIsUnknown() {

        TestData data = createPendingOrder();

        gatewayMode = GatewayMode.ERROR;

        PaymentResponse payment = paymentService.pay(data.orderId());

        assertEquals(PaymentStatus.UNKNOWN, payment.status());

        assertReservationKept(data);

        assertTrue(findOutboxIds(data.orderId()).isEmpty());

        // The provider returns 404 because this simulated
        // failure occurred before recording a transaction.
        //
        // A missing lookup result is still not sufficient
        // evidence of a definitive payment failure.
        PaymentResponse reconciled = paymentService.reconcile(payment.id());

        assertEquals(PaymentStatus.UNKNOWN, reconciled.status());

        assertReservationKept(data);

        assertTrue(findOutboxIds(data.orderId()).isEmpty());

        assertEquals(1, chargeRequests.get());

        assertEquals(1, lookupRequests.get());

        assertEquals(0, gatewayTransactions.size());
    }

    // =====================================================
    // TC05 - DUPLICATE PAYMENT REQUEST
    // =====================================================

    @Test
    void shouldNotChargeOrCreateOutboxEventTwice() {

        TestData data = createPendingOrder();

        PaymentResponse firstPayment = paymentService.pay(data.orderId());

        OutboxEvent firstOutbox = assertPaymentOutbox(firstPayment, "PaymentSucceeded");

        PaymentResponse secondPayment = paymentService.pay(data.orderId());

        assertEquals(firstPayment.id(), secondPayment.id());

        assertEquals(PaymentStatus.SUCCEEDED, secondPayment.status());

        assertPaymentConfirmed(data);

        OutboxEvent secondOutbox = assertPaymentOutbox(secondPayment, "PaymentSucceeded");

        // Duplicate requests must reuse the original
        // business result and the original event identity.
        assertEquals(firstOutbox.getId(), secondOutbox.getId());

        assertEquals(firstOutbox.getPayload(), secondOutbox.getPayload());

        assertEquals(1, chargeRequests.get());
        assertEquals(1L, countPaymentEvents(data.orderId(), "PaymentSucceeded"));

        System.out.println("""
                
                ========================================
                    PAYMENT OUTBOX IDEMPOTENCY TEST
                ========================================
                Payment requests   : 2
                Unique payments    : 1
                Gateway charges    : 1
                Outbox events      : 1
                Same event ID      : true
                Same payload       : true
                Inventory deducted : once
                ========================================
                """);
    }

    // =====================================================
    // TC06 - CANCELLED ORDER
    // =====================================================

    @Test
    void shouldRejectPaymentForCancelledOrder() {

        TestData data = createPendingOrder();

        orderService.cancel(data.orderId());

        // A cancelled order must not reach the gateway.
        assertThrows(RuntimeException.class, () -> paymentService.pay(data.orderId()));

        assertEquals(Order.Status.CANCELLED, orderService.getById(data.orderId()).status());

        assertReservationReleased(data);

        assertTrue(paymentRepository.findByOrderId(data.orderId()).isEmpty());

        assertTrue(findOutboxIds(data.orderId()).isEmpty());

        assertEquals(0, chargeRequests.get());
    }

    // =====================================================
    // TC07 - EXPIRED ORDER
    // =====================================================

    @Test
    void shouldRejectPaymentForExpiredOrder() {

        TestData data = createPendingOrder();

        // Advance the clock beyond the payment deadline.
        clock.setInstant(data.order().expiresAt().plusSeconds(1));

        assertTrue(orderService.expire(data.orderId()));

        assertThrows(RuntimeException.class, () -> paymentService.pay(data.orderId()));

        assertEquals(Order.Status.EXPIRED, orderService.getById(data.orderId()).status());

        assertReservationReleased(data);

        assertTrue(findOutboxIds(data.orderId()).isEmpty());

        assertTrue(paymentRepository.findByOrderId(data.orderId()).isEmpty());

        assertEquals(0, chargeRequests.get());
    }

    // =====================================================
    // TC08 - LATE PAYMENT RECONCILIATION
    // =====================================================

    @Test
    void shouldReconcilePaymentAfterOriginalOrderDeadline() {

        TestData data = createPendingOrder();

        gatewayMode = GatewayMode.TIMEOUT;

        PaymentResponse payment = paymentService.pay(data.orderId());

        assertEquals(PaymentStatus.UNKNOWN, payment.status());

        clock.setInstant(data.order().expiresAt().plusSeconds(60));

        // Once payment processing begins, the ordinary
        // order expiration workflow must not release its
        // reservations while the gateway outcome is unknown.
        assertFalse(orderService.expire(data.orderId()));

        assertThrows(RuntimeException.class, () -> orderService.cancel(data.orderId()));

        assertReservationKept(data);

        assertTrue(findOutboxIds(data.orderId()).isEmpty());

        PaymentResponse reconciled = paymentService.reconcile(payment.id());

        assertEquals(PaymentStatus.SUCCEEDED, reconciled.status());

        assertPaymentConfirmed(data);

        assertPaymentOutbox(reconciled, "PaymentSucceeded");

        assertEquals(1, chargeRequests.get());

        assertEquals(1, lookupRequests.get());
    }

    // =====================================================
    // TC09 - TX1 CLAIM ROLLBACK
    // =====================================================

    @Test
    void shouldRollbackOrderClaimWhenPaymentInsertFails() {

        TestData data = createPendingOrder();

        /**
         * Create a conflicting payment identity using
         * the idempotency key of the target order.
         *
         * This deliberately violates the payment table's
         * unique idempotency key constraint during TX1.
         */
        Payment conflictingPayment = Payment.create(UUID.randomUUID(), SALE_PRICE, "payment:" + data.orderId(), Instant.now());

        Payment persistedConflict = paymentRepository.save(conflictingPayment);

        try {

            assertThrows(DataIntegrityViolationException.class, () -> paymentService.pay(data.orderId()));

            // TX1 must roll back the order claim because
            // creating the payment record failed.
            var order = orderService.getById(data.orderId());

            assertEquals(Order.Status.PENDING_PAYMENT, order.status());

            var inventory = inventoryService.getByProductId(data.productId());

            var flashSale = flashSaleService.getById(data.flashSaleId());

            assertEquals(100L, inventory.totalStock());

            assertEquals(1L, inventory.reservedStock());

            assertEquals(1L, flashSale.reservedQuantity());

            assertTrue(paymentRepository.findByOrderId(data.orderId()).isEmpty());

            assertTrue(findOutboxIds(data.orderId()).isEmpty());

            assertEquals(0, chargeRequests.get());

        } finally {

            // Delete only the deliberately inserted
            // conflicting payment fixture.
            jdbcTemplate.update("DELETE FROM payments WHERE id = ?", persistedConflict.getId());
        }
    }

    // =====================================================
    // TC10 - CONCURRENT PAYMENT REQUESTS
    // =====================================================

    @Test
    void shouldCreateOnlyOnePaymentAndOutboxUnderConcurrency() throws Exception {

        TestData data = createPendingOrder();

        int requestCount = 100;

        int threadCount = 20;

        ExecutorService executor = Executors.newFixedThreadPool(threadCount);

        CountDownLatch startSignal = new CountDownLatch(1);

        Set<UUID> uniquePaymentIds = ConcurrentHashMap.newKeySet();

        AtomicInteger successfulResponses = new AtomicInteger();

        AtomicInteger processingResponses = new AtomicInteger();

        ConcurrentLinkedQueue<Throwable> errors = new ConcurrentLinkedQueue<>();

        List<Future<?>> futures = new ArrayList<>();

        long startTime = System.nanoTime();

        try {

            for (int i = 0; i < requestCount; i++) {

                futures.add(executor.submit(() -> {

                    try {

                        startSignal.await();

                        PaymentResponse response = paymentService.pay(data.orderId());

                        uniquePaymentIds.add(response.id());

                        if (response.status() == PaymentStatus.SUCCEEDED) {

                            successfulResponses.incrementAndGet();

                        } else if (response.status() == PaymentStatus.PROCESSING) {

                            processingResponses.incrementAndGet();

                        } else {

                            errors.add(new AssertionError("Unexpected payment status: " + response.status()));
                        }

                    } catch (InterruptedException ex) {

                        Thread.currentThread().interrupt();

                        errors.add(ex);

                    } catch (Exception ex) {

                        errors.add(ex);
                    }
                }));
            }

            // Release the workers simultaneously to
            // maximize contention on the same order.
            startSignal.countDown();

            for (Future<?> future : futures) {

                future.get(30, TimeUnit.SECONDS);
            }

        } finally {

            executor.shutdownNow();
        }

        double elapsedMs = (System.nanoTime() - startTime) / 1_000_000.0;

        assertTrue(errors.isEmpty(), () -> "Concurrent payment errors: " + errors);

        assertEquals(requestCount, successfulResponses.get() + processingResponses.get());

        assertEquals(1, uniquePaymentIds.size());

        assertEquals(1, chargeRequests.get());

        PaymentResponse finalPayment = paymentService.getByOrderId(data.orderId());

        assertEquals(PaymentStatus.SUCCEEDED, finalPayment.status());

        // Inventory must be confirmed exactly once.
        assertPaymentConfirmed(data);

        // Concurrent requests must not generate
        // multiple definitive integration events.
        assertPaymentOutbox(finalPayment, "PaymentSucceeded");

        assertEquals(1L, countPaymentEvents(data.orderId(), "PaymentSucceeded"));

        System.out.printf("""
                
                ========================================
                    CONCURRENT PAYMENT OUTBOX TEST
                ========================================
                Concurrent requests  : %d
                Worker threads       : %d
                SUCCEEDED responses  : %d
                PROCESSING responses : %d
                Unique payment IDs   : %d
                Gateway charges      : %d
                Outbox events        : %d
                System errors        : %d
                Final payment status : %s
                Duration             : %.2f ms
                ========================================
                %n""", requestCount, threadCount, successfulResponses.get(), processingResponses.get(), uniquePaymentIds.size(), chargeRequests.get(), findOutboxIds(data.orderId()).size(), errors.size(), finalPayment.status(), elapsedMs);
    }

    // =====================================================
    // TC11 - OUTBOX FAILURE, TX2 ROLLBACK AND RECOVERY
    // =====================================================

    /**
     * Verify the most important transactional outbox
     * failure scenario.
     * <p>
     * TX1:
     * Claim payment and order.
     * COMMIT.
     * <p>
     * External gateway:
     * Successfully charge the customer.
     * <p>
     * TX2:
     * Update payment.
     * Confirm order.
     * Confirm inventory.
     * Confirm flash sale.
     * Insert and flush outbox.
     * Inject exception.
     * ROLLBACK.
     * <p>
     * Recovery:
     * Query the existing gateway transaction.
     * Reapply TX2 successfully.
     * Create exactly one outgoing event.
     */
    @Test
    void shouldRollbackPaymentWorkflowWhenOutboxFails() {

        TestData data = createPendingOrder();

        gatewayMode = GatewayMode.SUCCESS;

        AtomicInteger injectedFailures = new AtomicInteger();

        // Obtain the underlying Mockito spy so that
        // stubbing does not accidentally invoke methods
        // through the Spring transactional proxy.
        OutboxService target = AopTestUtils.getUltimateTargetObject(outboxService);

        doAnswer(invocation -> {

            // Execute the actual event serialization,
            // repository insertion and database flush.
            invocation.callRealMethod();

            injectedFailures.incrementAndGet();

            // Fail after the outbox record has been
            // flushed but before the outer TX2 commits.
            throw new IllegalStateException("Injected failure after outbox insertion");

        }).when(target).enqueue(anyString(), anyString(), any(EventEnvelope.class));

        PaymentResponse rolledBackPayment;

        try {

            IllegalStateException exception = assertThrows(IllegalStateException.class, () -> paymentService.pay(data.orderId()));

            assertEquals("Injected failure after outbox insertion", exception.getMessage());

            assertEquals(1, injectedFailures.get(), "Failure must occur after real outbox insertion");

            // TX1 must remain committed.
            //
            // TX2 failed, so the locally persisted payment
            // must return to PROCESSING rather than SUCCEEDED.
            rolledBackPayment = paymentService.getByOrderId(data.orderId());

            assertEquals(PaymentStatus.PROCESSING, rolledBackPayment.status());

            assertNull(rolledBackPayment.gatewayTransactionId());

            // All order, inventory and flash sale changes
            // performed inside TX2 must also be rolled back.
            assertReservationKept(data);

            // The outbox insert was flushed before the
            // injected failure. It must not survive rollback.
            assertTrue(findOutboxIds(data.orderId()).isEmpty());

            // PostgreSQL rollback cannot undo an external
            // payment that has already been recorded.
            assertEquals(1, chargeRequests.get());

            assertEquals(1, gatewayTransactions.size());

            assertEquals(0, lookupRequests.get());

            System.out.println("""
                    
                    ========================================
                        PAYMENT OUTBOX TX2 ROLLBACK
                    ========================================
                    External gateway result : SUCCEEDED
                    Local payment status    : PROCESSING
                    Local order status      : PAYMENT_PROCESSING
                    Inventory total         : 100
                    Inventory reserved      : 1
                    Inventory available     : 99
                    Flash sale reserved     : 1
                    Flash sale sold         : 0
                    Outbox insert attempted : true
                    Persisted outbox events : 0
                    Gateway charges         : 1
                    Gateway lookups         : 0
                    TX2 rollback            : SUCCESS
                    ========================================
                    """);

        } finally {

            // Restore the original implementation before
            // reconciliation or subsequent test execution.
            doCallRealMethod().when(target).enqueue(anyString(), anyString(), any(EventEnvelope.class));
        }

        // =================================================
        // RECOVERY PHASE
        // =================================================

        // Reconciliation queries the previously submitted
        // payment instead of charging the customer again.
        PaymentResponse reconciled = paymentService.reconcile(rolledBackPayment.id());

        assertEquals(PaymentStatus.SUCCEEDED, reconciled.status());

        assertEquals(rolledBackPayment.id(), reconciled.id());

        assertNotNull(reconciled.gatewayTransactionId());

        // The second TX2 must successfully confirm
        // all business changes.
        assertPaymentConfirmed(data);

        OutboxEvent outbox = assertPaymentOutbox(reconciled, "PaymentSucceeded");

        // The external charge count must remain one.
        assertEquals(1, chargeRequests.get());

        assertEquals(1, lookupRequests.get());

        assertEquals(1, gatewayTransactions.size());

        assertEquals(1L, countPaymentEvents(data.orderId(), "PaymentSucceeded"));

        // Verify that another payment request after
        // recovery cannot create an additional event.
        PaymentResponse duplicate = paymentService.pay(data.orderId());

        assertEquals(reconciled.id(), duplicate.id());

        assertEquals(outbox.getId(), findSingleOutboxEvent(data.orderId()).getId());

        assertEquals(1, chargeRequests.get());

        assertPaymentConfirmed(data);

        System.out.printf("""
                
                ========================================
                    PAYMENT OUTBOX RECONCILIATION
                ========================================
                Payment status      : SUCCEEDED
                Order status        : PAID
                Inventory total     : 99
                Inventory reserved  : 0
                Inventory available : 99
                Flash sale reserved : 0
                Flash sale sold     : 1
                Gateway charges     : 1
                Gateway lookups     : 1
                Outbox events       : 1
                Event ID            : %s
                Event type          : %s
                Event status        : %s
                Duplicate events    : 0
                Recovery            : SUCCESS
                ========================================
                %n""", outbox.getId(), outbox.getEventType(), outbox.getStatus());
    }


    /**
     * Inject a failure after the real outbox insertion.
     *
     * This verifies that even flushed outbox records
     * are rolled back with the business transaction.
     */
    private void failAfterOutboxInsertion() {

        // Obtain the underlying Mockito spy rather than
        // stubbing the Spring transactional proxy.
        OutboxService target =
                AopTestUtils.getUltimateTargetObject(
                        outboxService
                );

        doAnswer(invocation -> {

            // Execute the actual serialization,
            // repository append and database flush.
            invocation.callRealMethod();

            // Simulate an infrastructure failure before
            // the outer payment transaction commits.
            throw new IllegalStateException(
                    "Injected failure after outbox insertion"
            );

        }).when(target).enqueue(
                anyString(),
                anyString(),
                any(EventEnvelope.class)
        );
    }

    private void restoreOutboxService() {

        OutboxService target =
                AopTestUtils.getUltimateTargetObject(
                        outboxService
                );

        // Restore the real implementation so that
        // reconciliation can complete successfully.
        doCallRealMethod().when(target).enqueue(
                anyString(),
                anyString(),
                any(EventEnvelope.class)
        );
    }


    /**
     * Verify the payment TX2 rollback and recovery behavior
     * using a real pending order created by the test fixture.
     *
     * The mock HTTP gateway must be configured to return
     * a successful payment response before invoking this method.
     */
    private void verifyOutboxFailureAndRecovery(UUID orderId) {

        failAfterOutboxInsertion();

        try {

            // TX1 commits the payment claim.
            // The gateway then confirms the external charge.
            //
            // TX2 must fail because the outbox spy throws
            // after performing the actual database insertion.
            assertThrows(IllegalStateException.class, () -> paymentService.pay(orderId));

            var payment = paymentService.getByOrderId(orderId);

            // The successful result from TX2 must be rolled
            // back, but the earlier TX1 claim remains committed.
            assertEquals(PaymentStatus.PROCESSING, payment.status());

            // The outbox record was flushed but must not survive
            // the rollback of its enclosing transaction.
            assertTrue(findOutboxIds(orderId).isEmpty());

            System.out.println("""
                
                ========================================
                    PAYMENT OUTBOX TX2 ROLLBACK
                ========================================
                External gateway result : SUCCEEDED
                Local payment status    : PROCESSING
                Persisted outbox events : 0
                TX2 rollback            : SUCCESS
                ========================================
                """);

        } finally {

            // Always restore the spy even when an assertion
            // fails. Other integration tests must not inherit
            // the injected failure.
            restoreOutboxService();
        }

        var currentPayment = paymentService.getByOrderId(orderId);

        // Reconcile using the existing gateway idempotency key.
        // This must perform a lookup rather than a new charge.
        var reconciled = paymentService.reconcile(currentPayment.id());

        assertEquals(PaymentStatus.SUCCEEDED, reconciled.status());

        var outbox = findSingleOutboxEvent(orderId);

        assertEquals("PaymentSucceeded", outbox.getEventType());

        assertEquals(OutboxStatus.PENDING, outbox.getStatus());

        System.out.println("""
            
            ========================================
                PAYMENT OUTBOX RECONCILIATION
            ========================================
            Payment status : SUCCEEDED
            Outbox events  : 1
            Event type     : PaymentSucceeded
            Recovery       : SUCCESS
            ========================================
            """);
    }

}
