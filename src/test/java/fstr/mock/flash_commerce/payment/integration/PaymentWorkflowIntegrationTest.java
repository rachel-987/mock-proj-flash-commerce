package fstr.mock.flash_commerce.payment.integration;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import fstr.mock.flash_commerce.catalog.dto.CreateProductRequest;
import fstr.mock.flash_commerce.catalog.service.ProductService;

import fstr.mock.flash_commerce.inventory.dto.CreateInventoryRequest;
import fstr.mock.flash_commerce.inventory.dto.InventoryResponse;
import fstr.mock.flash_commerce.inventory.service.InventoryService;

import fstr.mock.flash_commerce.flashsale.dto.CreateFlashSaleRequest;
import fstr.mock.flash_commerce.flashsale.dto.FlashSaleResponse;
import fstr.mock.flash_commerce.flashsale.service.FlashSaleService;

import fstr.mock.flash_commerce.order.dto.CreateOrderRequest;
import fstr.mock.flash_commerce.order.dto.OrderResponse;
import fstr.mock.flash_commerce.order.model.Order;
import fstr.mock.flash_commerce.order.service.OrderService;

import fstr.mock.flash_commerce.payment.dto.PaymentResponse;
import fstr.mock.flash_commerce.payment.exception.PaymentException;
import fstr.mock.flash_commerce.payment.model.Payment;
import fstr.mock.flash_commerce.payment.model.PaymentStatus;
import fstr.mock.flash_commerce.payment.repository.PaymentRepository;
import fstr.mock.flash_commerce.payment.service.PaymentService;

import fstr.mock.flash_commerce.shared.MutableClock;
import fstr.mock.flash_commerce.shared.exception.BusinessException;

import org.junit.jupiter.api.*;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;

import org.springframework.dao.DataIntegrityViolationException;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;

import java.math.BigDecimal;

import java.net.InetSocketAddress;

import java.nio.charset.StandardCharsets;

import java.time.Instant;
import java.time.ZoneOffset;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end application workflow tests.
 * <p>
 * Real modules, PostgreSQL and HTTP client.
 * A local HTTP server simulates the external provider.
 */
@SpringBootTest(properties = {"app.payment.processing.enabled=true", "app.scheduling.enabled=false", "app.cache.product.invalidation.enabled=false", "app.order.payment-timeout=15m", "spring.jpa.show-sql=false", "logging.level.org.hibernate.SQL=OFF"})
@Import(PaymentWorkflowIntegrationTest.ClockConfig.class)
class PaymentWorkflowIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-12-20T04:00:00Z");

    private static final Instant START = NOW.plusSeconds(3600);

    private static final Instant END = START.plusSeconds(3600);

    private static final BigDecimal PRICE = new BigDecimal("12000000");

    private static final AtomicInteger CHARGE_CALLS = new AtomicInteger();

    private static final AtomicInteger LOOKUP_CALLS = new AtomicInteger();

    private static final ConcurrentMap<String, String> TRANSACTIONS = new ConcurrentHashMap<>();

    private static volatile Mode mode = Mode.SUCCESS;

    private static volatile String gatewayTransactionId;

    private static HttpServer server;

    private static ExecutorService httpExecutor;

    private enum Mode {

        SUCCESS,

        DECLINED,

        TIMEOUT,

        ERROR
    }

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
    private PlatformTransactionManager transactionManager;

    @Autowired
    private MutableClock clock;

    @TestConfiguration
    static class ClockConfig {

        @Bean
        @Primary
        MutableClock testClock() {

            return new MutableClock(NOW, ZoneOffset.UTC);
        }
    }

    // ================================================
    // REAL HTTP TEST SERVER
    // ================================================

    @DynamicPropertySource
    static void configureGateway(DynamicPropertyRegistry registry) throws IOException {

        server = HttpServer.create(

                new InetSocketAddress("127.0.0.1", 0),

                0);

        httpExecutor = Executors.newCachedThreadPool();

        server.setExecutor(httpExecutor);

        server.createContext(

                "/payments/status",

                PaymentWorkflowIntegrationTest::handleLookup);

        server.createContext(

                "/payments",

                PaymentWorkflowIntegrationTest::handleCharge);

        server.start();

        registry.add(

                "app.payment.gateway.base-url",

                () -> "http://127.0.0.1:" + server.getAddress().getPort());

        registry.add(

                "app.payment.gateway.connect-timeout",

                () -> "1s");

        registry.add(

                "app.payment.gateway.read-timeout",

                () -> "1s");
    }

    private static void handleCharge(HttpExchange exchange) throws IOException {

        try (exchange) {

            exchange.getRequestBody().readAllBytes();

            CHARGE_CALLS.incrementAndGet();

            String key = exchange.getRequestHeaders().getFirst("Idempotency-Key");

            if (key == null) {

                respond(exchange, 400, "{}");

                return;
            }

            Mode currentMode = mode;

            if (currentMode == Mode.ERROR) {

                respond(exchange, 500, "{}");

                return;
            }

            String response;

            if (currentMode == Mode.DECLINED) {

                response = """
                        {
                            "status": "FAILED",
                            "transactionId": null,
                            "reason": "INSUFFICIENT_FUNDS"
                        }
                        """;

            } else {

                response = """
                        {
                            "status": "SUCCEEDED",
                            "transactionId": "%s",
                            "reason": null
                        }
                        """.formatted(gatewayTransactionId);
            }

            // Store the gateway outcome before
            // deliberately delaying the response.
            String previous = TRANSACTIONS.putIfAbsent(key, response);

            if (previous != null) {

                response = previous;

            } else if (currentMode == Mode.TIMEOUT) {

                try {

                    Thread.sleep(3000);

                } catch (InterruptedException ex) {

                    Thread.currentThread().interrupt();

                    return;
                }
            }

            respond(exchange, 200, response);

        } catch (IOException ex) {

            // Expected when the client disconnects
            // after a deliberate read timeout.
        }
    }

    private static void handleLookup(HttpExchange exchange) throws IOException {

        try (exchange) {

            LOOKUP_CALLS.incrementAndGet();

            String key = exchange.getRequestHeaders().getFirst("Idempotency-Key");

            String response = key == null

                    ? null

                    : TRANSACTIONS.get(key);

            if (response == null) {

                respond(exchange, 404, "{}");

            } else {

                respond(exchange, 200, response);
            }
        }
    }

    private static void respond(

            HttpExchange exchange,

            int status,

            String body

    ) throws IOException {

        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);

        exchange.getResponseHeaders()

                .set("Content-Type", "application/json");

        exchange.sendResponseHeaders(status, bytes.length);

        exchange.getResponseBody().write(bytes);
    }

    @BeforeEach
    void setUp() {

        clock.setInstant(NOW);

        mode = Mode.SUCCESS;

        CHARGE_CALLS.set(0);

        LOOKUP_CALLS.set(0);

        TRANSACTIONS.clear();

        gatewayTransactionId = "GW-" + UUID.randomUUID();
    }

    @AfterAll
    static void stopGateway() throws InterruptedException {

        if (server != null) {

            server.stop(0);
        }

        if (httpExecutor != null) {

            httpExecutor.shutdownNow();

            httpExecutor.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    // ================================================
    // TEST DATA
    // ================================================

    private record TestData(

            UUID productId,

            UUID flashSaleId,

            UUID orderId

    ) {
    }

    private TestData createTestData() {

        clock.setInstant(NOW);

        var product = productService.create(

                new CreateProductRequest(

                        "PAYMENT-" + UUID.randomUUID(),

                        "Payment Workflow Product",

                        "Payment integration test",

                        new BigDecimal("18000000")));

        inventoryService.create(

                new CreateInventoryRequest(product.id(), 100));

        FlashSaleResponse sale = flashSaleService.create(

                new CreateFlashSaleRequest(

                        product.id(),

                        "Payment Workflow Sale",

                        PRICE,

                        50,

                        1,

                        START,

                        END));

        flashSaleService.publish(sale.id());

        clock.setInstant(START.plusSeconds(60));

        OrderResponse order = orderService.create(

                new CreateOrderRequest(

                        UUID.randomUUID(),

                        sale.id(),

                        1),

                UUID.randomUUID().toString());

        return new TestData(

                product.id(),

                sale.id(),

                order.id());
    }

    private void assertConfirmed(TestData data) {

        InventoryResponse inventory = inventoryService.getByProductId(data.productId());

        FlashSaleResponse sale = flashSaleService.getById(data.flashSaleId());

        assertAll(

                () -> assertEquals(Order.Status.PAID, orderService.getById(data.orderId()).status()),

                () -> assertEquals(99, inventory.totalStock()),

                () -> assertEquals(0, inventory.reservedStock()),

                () -> assertEquals(99, inventory.availableStock()),

                () -> assertEquals(0, sale.reservedQuantity()),

                () -> assertEquals(1, sale.soldQuantity()),

                () -> assertEquals(49, sale.availableQuantity()));
    }

    private void assertReleased(TestData data) {

        InventoryResponse inventory = inventoryService.getByProductId(data.productId());

        FlashSaleResponse sale = flashSaleService.getById(data.flashSaleId());

        assertAll(

                () -> assertEquals(Order.Status.CANCELLED, orderService.getById(data.orderId()).status()),

                () -> assertEquals(100, inventory.totalStock()),

                () -> assertEquals(0, inventory.reservedStock()),

                () -> assertEquals(100, inventory.availableStock()),

                () -> assertEquals(0, sale.reservedQuantity()),

                () -> assertEquals(0, sale.soldQuantity()),

                () -> assertEquals(50, sale.availableQuantity()));
    }

    private void assertReservationKept(TestData data) {

        InventoryResponse inventory = inventoryService.getByProductId(data.productId());

        FlashSaleResponse sale = flashSaleService.getById(data.flashSaleId());

        assertAll(

                () -> assertEquals(100, inventory.totalStock()),

                () -> assertEquals(1, inventory.reservedStock()),

                () -> assertEquals(99, inventory.availableStock()),

                () -> assertEquals(1, sale.reservedQuantity()),

                () -> assertEquals(0, sale.soldQuantity()),

                () -> assertEquals(49, sale.availableQuantity()));
    }

    // ================================================
    // TC01: COMPLETE PAYMENT
    // ================================================

    @Test
    void shouldCompleteSuccessfulPaymentWorkflow() {

        TestData data = createTestData();

        PaymentResponse payment = paymentService.pay(data.orderId());

        assertEquals(PaymentStatus.SUCCEEDED, payment.status());

        assertEquals(0, PRICE.compareTo(payment.amount()));

        assertEquals(1, CHARGE_CALLS.get());

        assertConfirmed(data);

        System.out.println("""
                
                ========================================
                    COMPLETE PAYMENT WORKFLOW
                ========================================
                Payment status      : SUCCEEDED
                Order status        : PAID
                Inventory total     : 99
                Inventory reserved  : 0
                Flash sale sold     : 1
                Flash sale reserved : 0
                HTTP charge calls   : 1
                ========================================
                """);
    }

    // ================================================
    // TC02: CONFIRMED DECLINE
    // ================================================

    @Test
    void shouldReleaseReservationsAfterDecline() {

        TestData data = createTestData();

        mode = Mode.DECLINED;

        PaymentResponse payment = paymentService.pay(data.orderId());

        assertEquals(PaymentStatus.FAILED, payment.status());

        assertReleased(data);

        assertEquals(1, CHARGE_CALLS.get());

        System.out.println("""
                
                ========================================
                    PAYMENT COMPENSATION TEST
                ========================================
                Payment status      : FAILED
                Order status        : CANCELLED
                Inventory available : 100
                Flash sale available: 50
                Reservations released: true
                ========================================
                """);
    }

    // ================================================
    // TC03: TIMEOUT AND RECONCILIATION
    // ================================================

    @Test
    void shouldReconcileTimedOutPayment() {

        TestData data = createTestData();

        mode = Mode.TIMEOUT;

        PaymentResponse initial = paymentService.pay(data.orderId());

        assertEquals(PaymentStatus.UNKNOWN, initial.status());

        assertEquals(Order.Status.PAYMENT_PROCESSING, orderService.getById(data.orderId()).status());

        assertReservationKept(data);

        PaymentResponse reconciled = paymentService.reconcile(initial.id());

        assertEquals(PaymentStatus.SUCCEEDED, reconciled.status());

        assertConfirmed(data);

        assertEquals(1, CHARGE_CALLS.get());

        assertEquals(1, LOOKUP_CALLS.get());

        System.out.println("""
                
                ========================================
                    END-TO-END RECONCILIATION TEST
                ========================================
                Initial payment : UNKNOWN
                Initial order   : PAYMENT_PROCESSING
                Final payment   : SUCCEEDED
                Final order     : PAID
                Charge calls    : 1
                Status lookups  : 1
                Duplicate charge: false
                ========================================
                """);
    }

    // ================================================
    // TC04: GATEWAY ERROR
    // ================================================

    @Test
    void shouldKeepReservationAfterGatewayError() {

        TestData data = createTestData();

        mode = Mode.ERROR;

        PaymentResponse response = paymentService.pay(data.orderId());

        assertEquals(PaymentStatus.UNKNOWN, response.status());

        assertEquals(Order.Status.PAYMENT_PROCESSING, orderService.getById(data.orderId()).status());

        assertReservationKept(data);

        PaymentResponse reconciled = paymentService.reconcile(response.id());

        // A missing gateway transaction
        // is not a definitive failure.
        assertEquals(PaymentStatus.UNKNOWN, reconciled.status());

        assertEquals(1, CHARGE_CALLS.get());

        assertReservationKept(data);
    }

    // ================================================
    // TC05: DUPLICATE PAYMENT
    // ================================================

    @Test
    void shouldNotConfirmReservationTwice() {

        TestData data = createTestData();

        PaymentResponse first = paymentService.pay(data.orderId());

        PaymentResponse duplicate = paymentService.pay(data.orderId());

        assertEquals(first.id(), duplicate.id());

        assertEquals(1, CHARGE_CALLS.get());

        assertConfirmed(data);
    }

    // ================================================
    // TC06: CANCELLED ORDER
    // ================================================

    @Test
    void shouldNotChargeCancelledOrder() {

        TestData data = createTestData();

        orderService.cancel(data.orderId());

        assertThrows(PaymentException.class, () -> paymentService.pay(data.orderId()));

        assertEquals(0, CHARGE_CALLS.get());

        assertTrue(paymentRepository.findByOrderId(data.orderId()).isEmpty());

        assertReleased(data);
    }

    // ================================================
    // TC07: EXPIRED ORDER
    // ================================================

    @Test
    void shouldNotChargeOrderAfterDeadline() {

        TestData data = createTestData();

        OrderResponse order = orderService.getById(data.orderId());

        clock.setInstant(order.expiresAt());

        PaymentException exception = assertThrows(PaymentException.class, () -> paymentService.pay(data.orderId()));

        assertEquals(PaymentException.Code.ORDER_NOT_PAYABLE, exception.getCode());

        assertEquals(0, CHARGE_CALLS.get());

        assertTrue(paymentRepository.findByOrderId(data.orderId()).isEmpty());

        assertReservationKept(data);
    }

    // ================================================
    // TC08: LATE PAYMENT COMPLETION
    // ================================================

    @Test
    void shouldCompleteReconciledPaymentAfterDeadline() {

        TestData data = createTestData();

        mode = Mode.TIMEOUT;

        PaymentResponse initial = paymentService.pay(data.orderId());

        assertEquals(PaymentStatus.UNKNOWN, initial.status());

        OrderResponse order = orderService.getById(data.orderId());

        clock.setInstant(order.expiresAt().plusSeconds(1));

        assertFalse(orderService.expire(data.orderId()));

        assertThrows(BusinessException.class, () -> orderService.cancel(data.orderId()));

        PaymentResponse reconciled = paymentService.reconcile(initial.id());

        assertEquals(PaymentStatus.SUCCEEDED, reconciled.status());

        assertConfirmed(data);

        assertEquals(1, CHARGE_CALLS.get());
    }

    // ================================================
    // TC09: TX1 ATOMICITY
    // ================================================

    @Test
    void shouldRollbackOrderClaimWhenPaymentInsertFails() {

        TestData data = createTestData();

        // Intentionally occupy the idempotency key
        // using a different synthetic order ID.
        Payment conflictingPayment = Payment.create(UUID.randomUUID(), PRICE, "payment:" + data.orderId(), Instant.now());

        paymentRepository.save(conflictingPayment);

        assertThrows(DataIntegrityViolationException.class, () -> paymentService.pay(data.orderId()));

        assertEquals(Order.Status.PENDING_PAYMENT, orderService.getById(data.orderId()).status());

        assertTrue(paymentRepository.findByOrderId(data.orderId()).isEmpty());

        assertEquals(0, CHARGE_CALLS.get());

        assertReservationKept(data);

        System.out.println("""
                
                ========================================
                    ORDER PAYMENT ATOMIC CLAIM TEST
                ========================================
                Payment insert failed : true
                Order claim rolled back: true
                Final order status    : PENDING_PAYMENT
                HTTP charge calls     : 0
                Reservation kept      : true
                ========================================
                """);
    }

    // ================================================
    // TC10: CONCURRENT PAYMENT WORKFLOW
    // ================================================

    @Test
    void shouldProcessConcurrentPaymentsOnlyOnce() throws Exception {

        TestData data = createTestData();

        int requests = 100;

        int threads = 20;

        ExecutorService executor = Executors.newFixedThreadPool(threads);

        CountDownLatch ready = new CountDownLatch(threads);

        CountDownLatch start = new CountDownLatch(1);

        List<Future<PaymentResponse>> futures = new ArrayList<>();

        List<PaymentResponse> responses = new ArrayList<>();

        try {
            for (int i = 0; i < requests; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return paymentService.pay(data.orderId());
                }));
            }

            assertTrue(ready.await(5, TimeUnit.SECONDS));

            long started = System.nanoTime();

            start.countDown();

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);

            for (Future<PaymentResponse> future : futures) {

                long remaining = deadline - System.nanoTime();

                assertTrue(remaining > 0, "Concurrency test timed out");

                responses.add(future.get(remaining, TimeUnit.NANOSECONDS));
            }

            double durationMs = (System.nanoTime() - started) / 1_000_000.0;

            long uniqueIds = responses.stream().map(PaymentResponse::id).distinct().count();

            assertEquals(requests, responses.size());

            assertEquals(1L, uniqueIds);

            assertTrue(responses.stream().allMatch(response ->

                    response.status() == PaymentStatus.PROCESSING || response.status() == PaymentStatus.SUCCEEDED));

            assertEquals(1, CHARGE_CALLS.get());

            assertEquals(PaymentStatus.SUCCEEDED, paymentService.getByOrderId(data.orderId()).status());

            assertConfirmed(data);

            System.out.println("""
                    
                    ========================================
                        CONCURRENT PAYMENT WORKFLOW
                    ========================================
                    Total requests      : %d
                    Returned responses  : %d
                    Unique payment IDs  : %d
                    HTTP charge calls   : %d
                    Inventory confirmed : 1
                    Flash sale sold     : 1
                    Final order status  : PAID
                    Duration            : %.2f ms
                    ========================================
                    """.formatted(requests, responses.size(), uniqueIds, CHARGE_CALLS.get(), durationMs));
        } finally {

            start.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }
    }
}
