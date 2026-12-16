package fstr.mock.flash_commerce.order.integration;

import fstr.mock.flash_commerce.catalog.application.dto.CreateProductRequest;
import fstr.mock.flash_commerce.catalog.application.dto.ProductResponse;
import fstr.mock.flash_commerce.catalog.application.service.ProductService;

import fstr.mock.flash_commerce.inventory.application.dto.CreateInventoryRequest;
import fstr.mock.flash_commerce.inventory.application.dto.InventoryResponse;
import fstr.mock.flash_commerce.inventory.application.service.InventoryService;

import fstr.mock.flash_commerce.flashsale.application.dto.CreateFlashSaleRequest;
import fstr.mock.flash_commerce.flashsale.application.dto.FlashSaleResponse;
import fstr.mock.flash_commerce.flashsale.application.service.FlashSaleService;

import fstr.mock.flash_commerce.order.application.dto.CreateOrderRequest;
import fstr.mock.flash_commerce.order.application.dto.OrderResponse;
import fstr.mock.flash_commerce.order.domain.model.Order;
import fstr.mock.flash_commerce.order.application.service.OrderService;
import fstr.mock.flash_commerce.order.application.port.out.OrderRepository;

import fstr.mock.flash_commerce.shared.MutableClock;
import fstr.mock.flash_commerce.shared.exception.BusinessException;
import fstr.mock.flash_commerce.shared.exception.ErrorCode;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;
import java.util.Queue;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;

import fstr.mock.flash_commerce.order.infrastructure.scheduling.OrderExpirationScheduler;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntConsumer;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {"spring.jpa.show-sql=false", "spring.jpa.hibernate.ddl-auto=update", "logging.level.org.hibernate.SQL=OFF", "app.order.payment-timeout=15m", "app.scheduling.enabled=false"})

@Import(OrderIntegrationTest.ClockTestConfig.class)
class OrderIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-12-20T04:00:00Z");

    private static final Instant START = NOW.plusSeconds(3600);

    private static final Instant END = START.plusSeconds(3600);

    private static final BigDecimal ORIGINAL_PRICE = new BigDecimal("18000000");

    private static final BigDecimal SALE_PRICE = new BigDecimal("12000000");

    @Autowired
    private ProductService productService;

    @Autowired
    private InventoryService inventoryService;

    @Autowired
    private FlashSaleService flashSaleService;

    @Autowired
    private OrderService orderService;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private MutableClock clock;

    @Autowired
    private OrderExpirationScheduler expirationScheduler;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @TestConfiguration
    static class ClockTestConfig {

        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(NOW, ZoneOffset.UTC);
        }
    }

    @BeforeEach
    void setUp() {
        clock.setInstant(NOW);
    }

    // Các test và helper bên dưới đặt tiếp vào class này.
    private record TestData(UUID productId, UUID flashSaleId) {
    }

    private TestData createTestData(long inventoryStock, long flashSaleQuantity, long maxPerCustomer) {
        clock.setInstant(NOW);

        ProductResponse product = productService.create(new CreateProductRequest("TEST-" + UUID.randomUUID(), "Samsung Integration Test", "Order integration test product", ORIGINAL_PRICE));

        inventoryService.create(new CreateInventoryRequest(product.id(), inventoryStock));

        FlashSaleResponse flashSale = flashSaleService.create(new CreateFlashSaleRequest(product.id(), "Integration Test Campaign", SALE_PRICE, flashSaleQuantity, maxPerCustomer, START, END));

        flashSaleService.publish(flashSale.id());

        // Chuyển thời gian đến lúc Flash Sale đang diễn ra.

        clock.setInstant(START.plusSeconds(60));

        return new TestData(product.id(), flashSale.id());
    }

    private OrderResponse createOrder(TestData data, UUID customerId, String idempotencyKey) {
        return orderService.create(new CreateOrderRequest(customerId, data.flashSaleId(), 1), idempotencyKey);
    }

    private long countOrders(UUID flashSaleId) {

        Long count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM orders
                WHERE flash_sale_id = ?
                """, Long.class, flashSaleId);

        return count == null ? 0 : count;
    }

    //TC01 – Tạo Order thành công
    @Test
    void shouldCreateOrderAndReserveStock() {

        TestData data = createTestData(100, 50, 1);

        OrderResponse order = createOrder(data, UUID.randomUUID(), "REQ-001");

        InventoryResponse inventory = inventoryService.getByProductId(data.productId());

        FlashSaleResponse flashSale = flashSaleService.getById(data.flashSaleId());

        OrderResponse savedOrder = orderService.getById(order.id());

        assertAll(

                () -> assertEquals(Order.Status.PENDING_PAYMENT, savedOrder.status()),

                () -> assertEquals(SALE_PRICE, savedOrder.totalAmount()),

                () -> assertEquals(100, inventory.totalStock()),

                () -> assertEquals(1, inventory.reservedStock()),

                () -> assertEquals(99, inventory.availableStock()),

                () -> assertEquals(1, flashSale.reservedQuantity()),

                () -> assertEquals(49, flashSale.availableQuantity()),

                () -> assertEquals(1, countOrders(data.flashSaleId())));
    }

    // TC02 – Test Rollback thực sự
    @Test
    void shouldRollbackFlashSaleWhenInventoryInsufficient() {

        TestData data = createTestData(0, 10, 1);

        UUID customerId = UUID.randomUUID();

        BusinessException ex = assertThrows(BusinessException.class, () -> createOrder(data, customerId, "ROLLBACK-001"));

        FlashSaleResponse flashSale = flashSaleService.getById(data.flashSaleId());

        InventoryResponse inventory = inventoryService.getByProductId(data.productId());

        assertAll(

                () -> assertEquals(ErrorCode.INSUFFICIENT_STOCK, ex.getErrorCode()),

                () -> assertEquals(0, flashSale.reservedQuantity()),

                () -> assertEquals(10, flashSale.availableQuantity()),

                () -> assertEquals(0, inventory.reservedStock()),

                () -> assertEquals(0, countOrders(data.flashSaleId())),

                () -> assertTrue(orderRepository.findByCustomerIdAndIdempotencyKey(customerId, "ROLLBACK-001").isEmpty()));

        System.out.println("ROLLBACK TEST PASSED");
    }

    // TC03 – Idempotency
    @Test
    void shouldNotReserveTwiceForSameIdempotencyKey() {

        TestData data = createTestData(100, 50, 1);

        UUID customerId = UUID.randomUUID();

        OrderResponse first = createOrder(data, customerId, "SAME-KEY");

        OrderResponse second = createOrder(data, customerId, "SAME-KEY");

        InventoryResponse inventory = inventoryService.getByProductId(data.productId());

        FlashSaleResponse flashSale = flashSaleService.getById(data.flashSaleId());

        assertAll(() -> assertEquals(first.id(), second.id()),

                () -> assertEquals(1, countOrders(data.flashSaleId())),

                () -> assertEquals(1, inventory.reservedStock()),

                () -> assertEquals(1, flashSale.reservedQuantity()));
    }

    // TC04 – Idempotency Conflict
    @Test
    void shouldRejectSameKeyWithDifferentRequest() {

        TestData data = createTestData(100, 50, 5);

        UUID customerId = UUID.randomUUID();

        createOrder(data, customerId, "SAME-KEY");

        BusinessException ex = assertThrows(BusinessException.class, () -> orderService.create(new CreateOrderRequest(customerId, data.flashSaleId(), 2), "SAME-KEY"));

        assertEquals(ErrorCode.ORDER_IDEMPOTENCY_CONFLICT, ex.getErrorCode());

        assertEquals(1, countOrders(data.flashSaleId()));

        assertEquals(1, inventoryService.getByProductId(data.productId()).reservedStock());
    }

    // TC05 – Customer Purchase Limit
    @Test
    void shouldRejectCustomerExceedingPurchaseLimit() {

        TestData data = createTestData(100, 50, 1);

        UUID customerId = UUID.randomUUID();

        createOrder(data, customerId, "REQ-001");

        BusinessException ex = assertThrows(BusinessException.class, () -> createOrder(data, customerId, "REQ-002"));

        assertEquals(ErrorCode.FLASH_SALE_LIMIT_EXCEEDED, ex.getErrorCode());

        assertEquals(1, countOrders(data.flashSaleId()));

        assertEquals(1, flashSaleService.getById(data.flashSaleId()).reservedQuantity());
    }

    // TC06 – 1.000 khách tranh mua 50 suất
    @Test
    void shouldNotOversellFlashSaleConcurrently() throws InterruptedException {

        TestData data = createTestData(100, 50, 1);

        int requests = 1000;

        ConcurrentResult result = runConcurrent(requests, 50, index -> createOrder(data, UUID.randomUUID(), "REQ-" + index));

        printResult("FLASH SALE CONCURRENCY TEST", requests, data, result);

        InventoryResponse inventory = inventoryService.getByProductId(data.productId());

        FlashSaleResponse flashSale = flashSaleService.getById(data.flashSaleId());

        assertAll(() -> assertEquals(50, result.success.get()),

                () -> assertEquals(950, result.insufficientSaleQuantity.get()),

                () -> assertEquals(0, result.errors.get()),

                () -> assertEquals(50, countOrders(data.flashSaleId())),

                () -> assertEquals(50, result.orderIds.size()),

                () -> assertEquals(50, inventory.reservedStock()),

                () -> assertEquals(50, inventory.availableStock()),

                () -> assertEquals(50, flashSale.reservedQuantity()),

                () -> assertEquals(0, flashSale.availableQuantity()));
    }


    // TC07 – Concurrent Customer Purchase Limit
    @Test
    void shouldNotExceedCustomerLimitConcurrently() throws InterruptedException {

        TestData data = createTestData(100, 50, 1);

        UUID customerId = UUID.randomUUID();

        ConcurrentResult result = runConcurrent(100, 50, index -> createOrder(data, customerId, "REQ-" + index));

        printResult("CUSTOMER LIMIT CONCURRENCY TEST", 100, data, result);

        assertAll(() -> assertEquals(1, result.success.get()),

                () -> assertEquals(99, result.customerLimitExceeded.get()),

                () -> assertEquals(0, result.errors.get()),

                () -> assertEquals(1, countOrders(data.flashSaleId())),

                () -> assertEquals(1, inventoryService.getByProductId(data.productId()).reservedStock()),

                () -> assertEquals(1, flashSaleService.getById(data.flashSaleId()).reservedQuantity()));
    }

    // TC08 – Concurrent Idempotency (100 request giống hệt nhau, cùng Customer và cùng Idempotency Key)
    @Test
    void shouldCreateOnlyOneOrderForConcurrentDuplicateRequests() throws InterruptedException {

        TestData data = createTestData(100, 50, 1);

        UUID customerId = UUID.randomUUID();

        ConcurrentResult result = runConcurrent(100, 50, index -> createOrder(data, customerId, "SAME-IDEMPOTENCY-KEY"));

        printResult("IDEMPOTENCY CONCURRENCY TEST", 100, data, result);

        assertAll(() -> assertEquals(100, result.success.get()),

                () -> assertEquals(1, result.orderIds.size()),

                () -> assertEquals(1, countOrders(data.flashSaleId())),

                () -> assertEquals(0, result.errors.get()),

                () -> assertEquals(1, inventoryService.getByProductId(data.productId()).reservedStock()),

                () -> assertEquals(1, flashSaleService.getById(data.flashSaleId()).reservedQuantity()));
    }

    // TC09 – Inventory ít hơn Flash Sale Quota (kết hợp Atomic Update của Inventory và Rollback của Flash Sale)
    @Test
    void shouldRespectInventoryLimitConcurrently() throws InterruptedException {

        TestData data = createTestData(20, 50, 1);

        ConcurrentResult result = runConcurrent(100, 50, index -> createOrder(data, UUID.randomUUID(), "REQ-" + index));

        printResult("INVENTORY LIMIT CONCURRENCY TEST", 100, data, result);

        InventoryResponse inventory = inventoryService.getByProductId(data.productId());

        FlashSaleResponse flashSale = flashSaleService.getById(data.flashSaleId());

        assertAll(() -> assertEquals(20, result.success.get()),

                () -> assertEquals(80, result.insufficientStock.get()),

                () -> assertEquals(0, result.errors.get()),

                () -> assertEquals(20, countOrders(data.flashSaleId())),

                () -> assertEquals(20, inventory.reservedStock()),

                () -> assertEquals(0, inventory.availableStock()),

                () -> assertEquals(20, flashSale.reservedQuantity()),

                () -> assertEquals(30, flashSale.availableQuantity()));
    }

// ========================================
// CANCEL ORDER
// ========================================

    // TC10 - Cancel Order và release hàng
    @Test
    void shouldCancelOrderAndReleaseReservation() {

        TestData data = createTestData(100, 50, 1);

        OrderResponse order = createOrder(data, UUID.randomUUID(), "CANCEL-001");

        OrderResponse cancelled = orderService.cancel(order.id());

        assertEquals(Order.Status.CANCELLED, cancelled.status());

        assertEquals(Order.Status.CANCELLED, orderService.getById(order.id()).status());

        assertFalse(cancelled.canPay());

        assertReservationState(data, 100, 50, 0);

        assertEquals(1, countOrders(data.flashSaleId()));
    }


    // TC11 - Cancel nhiều lần không release trùng
    @Test
    void shouldNotReleaseTwiceWhenCancellingOrder() {

        TestData data = createTestData(100, 50, 1);

        OrderResponse orderA = createOrder(data, UUID.randomUUID(), "CANCEL-A");

        OrderResponse orderB = createOrder(data, UUID.randomUUID(), "CANCEL-B");

        orderService.cancel(orderA.id());

        OrderResponse repeated = orderService.cancel(orderA.id());

        assertEquals(Order.Status.CANCELLED, repeated.status());

        assertEquals(Order.Status.PENDING_PAYMENT, orderService.getById(orderB.id()).status());

        // Reservation của Order B phải được giữ nguyên.
        assertReservationState(data, 100, 50, 1);

        assertEquals(2, countOrders(data.flashSaleId()));
    }


// ========================================
// EXPIRE ORDER
// ========================================

    // TC12 - Không expire trước deadline
    @Test
    void shouldNotExpireOrderBeforeDeadline() {

        TestData data = createTestData(100, 50, 1);

        OrderResponse order = createOrder(data, UUID.randomUUID(), "EXPIRE-001");

        clock.setInstant(order.expiresAt().minusSeconds(1));

        boolean expired = orderService.expire(order.id());

        assertFalse(expired);

        assertEquals(Order.Status.PENDING_PAYMENT, orderService.getById(order.id()).status());

        assertReservationState(data, 100, 50, 1);
    }


    // TC13 - Expire đúng deadline và release hàng
    @Test
    void shouldExpireOrderAndReleaseReservation() {

        TestData data = createTestData(100, 50, 1);

        OrderResponse order = createOrder(data, UUID.randomUUID(), "EXPIRE-001");

        clock.setInstant(order.expiresAt());

        boolean expired = orderService.expire(order.id());

        assertTrue(expired);

        OrderResponse response = orderService.getById(order.id());

        assertEquals(Order.Status.EXPIRED, response.status());

        assertTrue(response.expired());
        assertFalse(response.canPay());

        assertReservationState(data, 100, 50, 0);
    }


    // TC14 - Không expire hai lần
    @Test
    void shouldNotReleaseTwiceWhenExpiringOrder() {

        TestData data = createTestData(100, 50, 1);

        OrderResponse orderA = createOrder(data, UUID.randomUUID(), "EXPIRE-A");

        OrderResponse orderB = createOrder(data, UUID.randomUUID(), "EXPIRE-B");

        clock.setInstant(orderA.expiresAt());

        assertTrue(orderService.expire(orderA.id()));

        assertFalse(orderService.expire(orderA.id()));

        assertEquals(Order.Status.EXPIRED, orderService.getById(orderA.id()).status());

        assertEquals(Order.Status.PENDING_PAYMENT, orderService.getById(orderB.id()).status());

        assertReservationState(data, 100, 50, 1);
    }


// ========================================
// FIND EXPIRED ORDERS
// ========================================

    // TC15 - Repository chỉ tìm Order hết hạn
// và vẫn PENDING_PAYMENT
    @Test
    void shouldFindOnlyExpiredPendingOrders() {

        TestData data = createTestData(100, 50, 1);

        OrderResponse expiredOrder = createOrder(data, UUID.randomUUID(), "FIND-EXPIRED");

        OrderResponse cancelledOrder = createOrder(data, UUID.randomUUID(), "FIND-CANCELLED");

        orderService.cancel(cancelledOrder.id());

        clock.setInstant(clock.instant().plusSeconds(300));

        OrderResponse activeOrder = createOrder(data, UUID.randomUUID(), "FIND-ACTIVE");

        clock.setInstant(expiredOrder.expiresAt());

        List<UUID> ids = orderService.findExpiredOrderIds(Integer.MAX_VALUE);

        assertTrue(ids.contains(expiredOrder.id()));

        assertFalse(ids.contains(cancelledOrder.id()));

        assertFalse(ids.contains(activeOrder.id()));
    }


// ========================================
// CUSTOMER PURCHASE LIMIT
// ========================================

    // TC16 - Cancel xong được mua lại
    @Test
    void shouldAllowCustomerToPurchaseAgainAfterCancel() {

        TestData data = createTestData(100, 50, 1);

        UUID customerId = UUID.randomUUID();

        OrderResponse firstOrder = createOrder(data, customerId, "REBUY-001");

        orderService.cancel(firstOrder.id());

        OrderResponse secondOrder = createOrder(data, customerId, "REBUY-002");

        assertNotEquals(firstOrder.id(), secondOrder.id());

        assertEquals(Order.Status.PENDING_PAYMENT, secondOrder.status());

        assertEquals(1, orderRepository.sumPurchasedQuantity(customerId, data.flashSaleId()));

        assertEquals(2, countOrders(data.flashSaleId()));

        assertReservationState(data, 100, 50, 1);
    }


    // TC17 - Expire xong được mua lại
    @Test
    void shouldAllowCustomerToPurchaseAgainAfterExpire() {

        TestData data = createTestData(100, 50, 1);

        UUID customerId = UUID.randomUUID();

        OrderResponse firstOrder = createOrder(data, customerId, "REBUY-001");

        clock.setInstant(firstOrder.expiresAt());

        assertTrue(orderService.expire(firstOrder.id()));

        OrderResponse secondOrder = createOrder(data, customerId, "REBUY-002");

        assertNotEquals(firstOrder.id(), secondOrder.id());

        assertEquals(Order.Status.PENDING_PAYMENT, secondOrder.status());

        assertEquals(1, orderRepository.sumPurchasedQuantity(customerId, data.flashSaleId()));

        assertEquals(2, countOrders(data.flashSaleId()));

        assertReservationState(data, 100, 50, 1);
    }


// ========================================
// CONCURRENT CANCEL
// ========================================

    // TC18 - 100 request cùng Cancel một Order
    @Test
    void shouldCancelOnlyOnceConcurrently() throws InterruptedException {

        TestData data = createTestData(100, 50, 1);

        OrderResponse targetOrder = createOrder(data, UUID.randomUUID(), "TARGET-CANCEL");

        OrderResponse otherOrder = createOrder(data, UUID.randomUUID(), "OTHER-ORDER");

        AtomicInteger success = new AtomicInteger();

        long duration = runLifecycleConcurrent(100, 50, index -> {

            OrderResponse response = orderService.cancel(targetOrder.id());

            assertEquals(Order.Status.CANCELLED, response.status());

            success.incrementAndGet();
        });

        assertEquals(100, success.get());

        assertEquals(Order.Status.CANCELLED, orderService.getById(targetOrder.id()).status());

        assertEquals(Order.Status.PENDING_PAYMENT, orderService.getById(otherOrder.id()).status());

        assertReservationState(data, 100, 50, 1);

        assertEquals(2, countOrders(data.flashSaleId()));

        System.out.println("""
                
                ========================================
                     CONCURRENT CANCEL TEST
                ========================================
                Total requests      : 100
                Success responses   : %d
                Actual releases     : 1 (net)
                Remaining reserved  : 1
                Duration            : %d ms
                ========================================
                """.formatted(success.get(), duration));
    }


// ========================================
// CONCURRENT EXPIRE
// ========================================

    // TC19 - 100 request cùng expire một Order
    @Test
    void shouldExpireOnlyOnceConcurrently() throws InterruptedException {

        TestData data = createTestData(100, 50, 1);

        OrderResponse targetOrder = createOrder(data, UUID.randomUUID(), "TARGET-EXPIRE");

        OrderResponse otherOrder = createOrder(data, UUID.randomUUID(), "OTHER-ORDER");

        clock.setInstant(targetOrder.expiresAt());

        AtomicInteger expired = new AtomicInteger();

        AtomicInteger skipped = new AtomicInteger();

        long duration = runLifecycleConcurrent(100, 50, index -> {

            boolean result = orderService.expire(targetOrder.id());

            if (result) {
                expired.incrementAndGet();
            } else {
                skipped.incrementAndGet();
            }
        });

        assertEquals(1, expired.get());
        assertEquals(99, skipped.get());

        assertEquals(Order.Status.EXPIRED, orderService.getById(targetOrder.id()).status());

        assertEquals(Order.Status.PENDING_PAYMENT, orderService.getById(otherOrder.id()).status());

        assertReservationState(data, 100, 50, 1);

        System.out.println("""
                
                ========================================
                     CONCURRENT EXPIRE TEST
                ========================================
                Total requests      : 100
                Expired             : %d
                Skipped             : %d
                Remaining reserved  : 1
                Duration            : %d ms
                ========================================
                """.formatted(expired.get(), skipped.get(), duration));
    }


// ========================================
// CONCURRENT CANCEL & EXPIRE
// ========================================

    // TC20 - Cancel và Expire đồng thời
    @Test
    void shouldNotReleaseTwiceWhenCancelAndExpireConcurrently() throws InterruptedException {

        TestData data = createTestData(100, 50, 1);

        OrderResponse targetOrder = createOrder(data, UUID.randomUUID(), "TARGET-ORDER");

        OrderResponse otherOrder = createOrder(data, UUID.randomUUID(), "OTHER-ORDER");

        clock.setInstant(targetOrder.expiresAt());

        AtomicInteger cancelSuccess = new AtomicInteger();

        AtomicInteger cancelRejected = new AtomicInteger();

        AtomicInteger expireSuccess = new AtomicInteger();

        AtomicInteger expireSkipped = new AtomicInteger();

        long duration = runLifecycleConcurrent(100, 50, index -> {

            if (index % 2 == 0) {

                try {

                    orderService.cancel(targetOrder.id());

                    cancelSuccess.incrementAndGet();

                } catch (BusinessException ex) {

                    if (ex.getErrorCode() == ErrorCode.INVALID_ORDER_STATE) {

                        cancelRejected.incrementAndGet();

                    } else {
                        throw ex;
                    }
                }

            } else {

                boolean expired = orderService.expire(targetOrder.id());

                if (expired) {
                    expireSuccess.incrementAndGet();
                } else {
                    expireSkipped.incrementAndGet();
                }
            }
        });

        OrderResponse finalOrder = orderService.getById(targetOrder.id());

        assertTrue(finalOrder.status() == Order.Status.CANCELLED || finalOrder.status() == Order.Status.EXPIRED);

        assertEquals(50, cancelSuccess.get() + cancelRejected.get());

        assertEquals(50, expireSuccess.get() + expireSkipped.get());

        if (finalOrder.status() == Order.Status.CANCELLED) {

            assertEquals(50, cancelSuccess.get());
            assertEquals(0, cancelRejected.get());

            assertEquals(0, expireSuccess.get());
            assertEquals(50, expireSkipped.get());

        } else {

            assertEquals(0, cancelSuccess.get());
            assertEquals(50, cancelRejected.get());

            assertEquals(1, expireSuccess.get());
            assertEquals(49, expireSkipped.get());
        }

        assertEquals(Order.Status.PENDING_PAYMENT, orderService.getById(otherOrder.id()).status());

        assertReservationState(data, 100, 50, 1);

        assertEquals(2, countOrders(data.flashSaleId()));

        System.out.println("""
                
                ========================================
                     CANCEL VS EXPIRE TEST
                ========================================
                Total requests      : 100
                Cancel success      : %d
                Cancel rejected     : %d
                Expire success      : %d
                Expire skipped      : %d
                Final order status  : %s
                Remaining reserved  : 1
                Duration            : %d ms
                ========================================
                """.formatted(cancelSuccess.get(), cancelRejected.get(), expireSuccess.get(), expireSkipped.get(), finalOrder.status(), duration));
    }


// ========================================
// ROLLBACK WHEN RELEASE FAILS
// ========================================

    // TC21 - Flash Sale release thành công
// nhưng Inventory release thất bại
    @Test
    void shouldRollbackCancelWhenInventoryReleaseFails() {

        TestData data = createTestData(100, 50, 1);

        OrderResponse order = createOrder(data, UUID.randomUUID(), "ROLLBACK-CANCEL");

        // Cố tình tạo dữ liệu không nhất quán để test rollback.
        // Chỉ thực hiện trên dữ liệu riêng của test này.

        jdbcTemplate.update("""
                UPDATE inventories
                SET reserved_stock = 0,
                    version = version + 1
                WHERE product_id = ?
                """, data.productId());

        try {

            BusinessException ex = assertThrows(BusinessException.class, () -> orderService.cancel(order.id()));

            assertEquals(ErrorCode.INSUFFICIENT_RESERVED_STOCK, ex.getErrorCode());

            // Order phải giữ nguyên trạng thái.
            assertEquals(Order.Status.PENDING_PAYMENT, orderService.getById(order.id()).status());

            // Flash Sale release phải bị rollback.
            FlashSaleResponse flashSale = flashSaleService.getById(data.flashSaleId());

            assertEquals(1, flashSale.reservedQuantity());

            assertEquals(49, flashSale.availableQuantity());

            assertEquals(0, inventoryService.getByProductId(data.productId()).reservedStock());

            System.out.println("CANCEL ROLLBACK TEST PASSED");

        } finally {

            // Khôi phục dữ liệu test đã cố tình làm sai.
            jdbcTemplate.update("""
                    UPDATE inventories
                    SET reserved_stock = 1,
                        version = version + 1
                    WHERE product_id = ?
                    """, data.productId());
        }
    }


// ========================================
// SCHEDULER
// ========================================

    // TC22 - Scheduler xử lý Order hết hạn
    @Test
    void shouldExpireOrdersThroughScheduler() {

        TestData data = createTestData(100, 50, 1);

        OrderResponse order = createOrder(data, UUID.randomUUID(), "SCHEDULER-001");

        clock.setInstant(order.expiresAt());

        // Database đang dùng chung với các lần test trước.
        // Tính số lượt cần chạy để không giả định Order
        // vừa tạo luôn nằm trong batch đầu tiên.

        int pendingExpired = orderService.findExpiredOrderIds(Integer.MAX_VALUE).size();

        int maxRounds = (pendingExpired + 99) / 100;

        for (int i = 0; i < maxRounds; i++) {

            expirationScheduler.expireOrders();

            if (orderService.getById(order.id()).status() == Order.Status.EXPIRED) {

                break;
            }
        }

        assertEquals(Order.Status.EXPIRED, orderService.getById(order.id()).status());

        assertReservationState(data, 100, 50, 0);
    }


// ================================================
// PAYMENT CLAIM INTEGRATION TESTS
// ================================================

    /**
     * IT01 - Claim a real order and preserve
     * its inventory and flash sale reservations.
     */
    @Test
    void shouldClaimOrderForPayment() {

        TestData data = createTestData(100, 50, 1);

        OrderResponse order = createOrder(
                data,
                UUID.randomUUID(),
                "PAYMENT-CLAIM"
        );

        OrderResponse claimed =
                claimOrderForPayment(order.id());

        assertEquals(
                Order.Status.PAYMENT_PROCESSING,
                claimed.status()
        );

        OrderResponse persisted =
                orderService.getById(order.id());

        assertEquals(
                Order.Status.PAYMENT_PROCESSING,
                persisted.status()
        );

        assertFalse(persisted.canPay());

        assertReservationState(data, 100, 50, 1);
    }

    /**
     * IT02 - Claim must run within an existing
     * application transaction.
     */
    @Test
    void shouldRequireTransactionForPaymentClaim() {

        TestData data = createTestData(100, 50, 1);

        OrderResponse order = createOrder(
                data,
                UUID.randomUUID(),
                "CLAIM-NO-TX"
        );

        assertThrows(
                IllegalTransactionStateException.class,
                () -> orderService.claimForPayment(order.id())
        );

        assertEquals(
                Order.Status.PENDING_PAYMENT,
                orderService.getById(order.id()).status()
        );

        assertReservationState(data, 100, 50, 1);
    }

    /**
     * IT03 - Claim must roll back with the
     * caller's transaction.
     */
    @Test
    void shouldRollbackOrderPaymentClaim() {

        TestData data = createTestData(100, 50, 1);

        OrderResponse order = createOrder(
                data,
                UUID.randomUUID(),
                "CLAIM-ROLLBACK"
        );

        TransactionTemplate template =
                new TransactionTemplate(transactionManager);

        template.executeWithoutResult(status -> {

            OrderResponse claimed =
                    orderService.claimForPayment(order.id());

            assertEquals(
                    Order.Status.PAYMENT_PROCESSING,
                    claimed.status()
            );

            status.setRollbackOnly();
        });

        OrderResponse persisted =
                orderService.getById(order.id());

        assertEquals(
                Order.Status.PENDING_PAYMENT,
                persisted.status()
        );

        assertTrue(persisted.canPay());

        assertReservationState(data, 100, 50, 1);

        System.out.println("""
            
            ========================================
                ORDER PAYMENT CLAIM ROLLBACK TEST
            ========================================
            Claimed inside TX : PAYMENT_PROCESSING
            Transaction result: ROLLBACK
            Final DB status   : PENDING_PAYMENT
            Reservation kept  : true
            ========================================
            """);
    }

    /**
     * IT04 - Cancellation must not release
     * a reservation while payment is processing.
     */
    @Test
    void shouldNotCancelOrderDuringPaymentProcessing() {

        TestData data = createTestData(100, 50, 1);

        OrderResponse order = createOrder(
                data,
                UUID.randomUUID(),
                "PROCESSING-CANCEL"
        );

        claimOrderForPayment(order.id());

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> orderService.cancel(order.id())
        );

        assertEquals(
                ErrorCode.INVALID_ORDER_STATE,
                ex.getErrorCode()
        );

        assertEquals(
                Order.Status.PAYMENT_PROCESSING,
                orderService.getById(order.id()).status()
        );

        assertReservationState(data, 100, 50, 1);
    }

    /**
     * IT05 - Normal order expiration must skip
     * orders whose payments have already started.
     */
    @Test
    void shouldNotExpireOrderDuringPaymentProcessing() {

        TestData data = createTestData(100, 50, 1);

        OrderResponse order = createOrder(
                data,
                UUID.randomUUID(),
                "PROCESSING-EXPIRE"
        );

        claimOrderForPayment(order.id());

        clock.setInstant(
                order.expiresAt().plusSeconds(1)
        );

        boolean expired =
                orderService.expire(order.id());

        assertFalse(expired);

        assertEquals(
                Order.Status.PAYMENT_PROCESSING,
                orderService.getById(order.id()).status()
        );

        assertReservationState(data, 100, 50, 1);
    }

    /**
     * IT06 - Expiration queries must not return
     * PAYMENT_PROCESSING orders.
     */
    @Test
    void shouldExcludeProcessingOrdersFromExpirationQuery() {

        TestData data = createTestData(100, 50, 1);

        OrderResponse processing = createOrder(
                data,
                UUID.randomUUID(),
                "PROCESSING-QUERY"
        );

        OrderResponse pending = createOrder(
                data,
                UUID.randomUUID(),
                "PENDING-QUERY"
        );

        claimOrderForPayment(processing.id());

        clock.setInstant(
                pending.expiresAt().plusSeconds(1)
        );

        List<UUID> expiredIds =
                orderService.findExpiredOrderIds(
                        Integer.MAX_VALUE
                );

        assertFalse(
                expiredIds.contains(processing.id())
        );

        assertTrue(
                expiredIds.contains(pending.id())
        );
    }

    /**
     * IT07 - PAYMENT_PROCESSING orders must continue
     * to count against customer purchase limits.
     */
    @Test
    void shouldCountProcessingOrderAgainstPurchaseLimit() {

        TestData data = createTestData(100, 50, 1);

        UUID customerId = UUID.randomUUID();

        OrderResponse first = createOrder(
                data,
                customerId,
                "LIMIT-PAYMENT-001"
        );

        claimOrderForPayment(first.id());

        long purchasedQuantity =
                orderRepository.sumPurchasedQuantity(
                        customerId,
                        data.flashSaleId()
                );

        assertEquals(1, purchasedQuantity);

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> createOrder(
                        data,
                        customerId,
                        "LIMIT-PAYMENT-002"
                )
        );

        assertEquals(
                ErrorCode.FLASH_SALE_LIMIT_EXCEEDED,
                ex.getErrorCode()
        );

        assertEquals(
                1,
                countOrders(data.flashSaleId())
        );

        assertReservationState(data, 100, 50, 1);

        System.out.println("""
            
            ========================================
                PAYMENT PROCESSING PURCHASE LIMIT
            ========================================
            Max per customer    : 1
            Processing quantity : 1
            Second order       : REJECTED
            Purchase limit kept: true
            ========================================
            """);
    }

    /**
     * IT08 - An order that has already expired
     * cannot be claimed for payment.
     */
    @Test
    void shouldRejectClaimForExpiredOrder() {

        TestData data = createTestData(100, 50, 1);

        OrderResponse order = createOrder(
                data,
                UUID.randomUUID(),
                "EXPIRED-PAYMENT"
        );

        clock.setInstant(order.expiresAt());

        assertTrue(orderService.expire(order.id()));

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> claimOrderForPayment(order.id())
        );

        assertEquals(
                ErrorCode.INVALID_ORDER_STATE,
                ex.getErrorCode()
        );

        assertEquals(
                Order.Status.EXPIRED,
                orderService.getById(order.id()).status()
        );

        assertReservationState(data, 100, 50, 0);
    }

    /**
     * IT09 - Payment must not claim an order
     * whose deadline has elapsed, even when the
     * expiration scheduler has not processed it yet.
     */
    @Test
    void shouldRejectClaimAfterDeadlineBeforeSchedulerRuns() {

        TestData data = createTestData(100, 50, 1);

        OrderResponse order = createOrder(
                data,
                UUID.randomUUID(),
                "UNPROCESSED-EXPIRED"
        );

        clock.setInstant(order.expiresAt());

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> claimOrderForPayment(order.id())
        );

        assertEquals(
                ErrorCode.ORDER_EXPIRED,
                ex.getErrorCode()
        );

        assertEquals(
                Order.Status.PENDING_PAYMENT,
                orderService.getById(order.id()).status()
        );

        // Reservation is still present until the
        // normal expiration transaction releases it.
        assertReservationState(data, 100, 50, 1);
    }

    /**
     * IT10 - Payment claim and cancellation
     * compete for the same PostgreSQL row lock.
     *
     * Exactly one business operation must win.
     */
    @Test
    void shouldPreventPaymentClaimAndCancelRaceCondition()
            throws InterruptedException {

        TestData data = createTestData(100, 50, 1);

        OrderResponse order = createOrder(
                data,
                UUID.randomUUID(),
                "PAYMENT-CANCEL-RACE"
        );

        AtomicInteger claimSuccess =
                new AtomicInteger();

        AtomicInteger cancelSuccess =
                new AtomicInteger();

        AtomicInteger rejected =
                new AtomicInteger();

        long duration = runLifecycleConcurrent(
                2,
                2,
                index -> {

                    try {

                        if (index == 0) {

                            claimOrderForPayment(order.id());

                            claimSuccess.incrementAndGet();

                        } else {

                            orderService.cancel(order.id());

                            cancelSuccess.incrementAndGet();
                        }

                    } catch (BusinessException ex) {

                        if (ex.getErrorCode()
                                == ErrorCode.INVALID_ORDER_STATE) {

                            rejected.incrementAndGet();

                        } else {

                            throw ex;
                        }
                    }
                }
        );

        OrderResponse persisted =
                orderService.getById(order.id());

        assertEquals(
                1,
                claimSuccess.get() + cancelSuccess.get()
        );

        assertEquals(
                1,
                rejected.get()
        );

        if (claimSuccess.get() == 1) {

            assertEquals(
                    Order.Status.PAYMENT_PROCESSING,
                    persisted.status()
            );

            assertReservationState(
                    data, 100, 50, 1
            );

        } else {

            assertEquals(
                    Order.Status.CANCELLED,
                    persisted.status()
            );

            assertReservationState(
                    data, 100, 50, 0
            );
        }

        System.out.println("""
            
            ========================================
                PAYMENT CLAIM VS CANCEL RACE TEST
            ========================================
            Concurrent operations : 2
            Payment claim success : %d
            Cancellation success  : %d
            Rejected operations   : %d
            Final order status    : %s
            Duration              : %d ms
            ========================================
            """.formatted(
                claimSuccess.get(),
                cancelSuccess.get(),
                rejected.get(),
                persisted.status(),
                duration
        ));
    }

// ========================================
// NEW TEST HELPERS
// ========================================

    private void assertReservationState(TestData data, long inventoryTotal, long saleTotal, long expectedReserved) {

        InventoryResponse inventory = inventoryService.getByProductId(data.productId());

        FlashSaleResponse flashSale = flashSaleService.getById(data.flashSaleId());

        assertAll(

                () -> assertEquals(inventoryTotal, inventory.totalStock(), "Inventory total mismatch"),

                () -> assertEquals(expectedReserved, inventory.reservedStock(), "Inventory reserved mismatch"),

                () -> assertEquals(inventoryTotal - expectedReserved, inventory.availableStock(), "Inventory available mismatch"),

                () -> assertEquals(saleTotal, flashSale.totalQuantity(), "Flash Sale total mismatch"),

                () -> assertEquals(expectedReserved, flashSale.reservedQuantity(), "Flash Sale reserved mismatch"),

                () -> assertEquals(0, flashSale.soldQuantity(), "Flash Sale sold mismatch"),

                () -> assertEquals(saleTotal - expectedReserved, flashSale.availableQuantity(), "Flash Sale available mismatch"));
    }


    private long runLifecycleConcurrent(int requests, int threads, IntConsumer action) throws InterruptedException {

        ExecutorService executor = Executors.newFixedThreadPool(threads);

        CountDownLatch start = new CountDownLatch(1);

        CountDownLatch done = new CountDownLatch(requests);

        Queue<Throwable> errors = new ConcurrentLinkedQueue<>();

        try {

            for (int i = 0; i < requests; i++) {

                final int index = i;

                executor.submit(() -> {

                    try {

                        start.await();

                        action.accept(index);

                    } catch (InterruptedException ex) {

                        Thread.currentThread().interrupt();

                        errors.add(ex);

                    } catch (Throwable ex) {

                        errors.add(ex);

                    } finally {

                        done.countDown();
                    }
                });
            }

            long startTime = System.nanoTime();

            start.countDown();

            boolean completed = done.await(120, TimeUnit.SECONDS);

            long duration = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startTime);

            assertTrue(completed, "Concurrent lifecycle test timed out");

            errors.stream().limit(5).forEach(Throwable::printStackTrace);

            assertTrue(errors.isEmpty(), "Concurrent errors: " + errors.size());

            return duration;

        } finally {

            executor.shutdownNow();

            executor.awaitTermination(10, TimeUnit.SECONDS);
        }
    }


    private static class ConcurrentResult {

        final AtomicInteger success = new AtomicInteger();

        final AtomicInteger insufficientStock = new AtomicInteger();

        final AtomicInteger insufficientSaleQuantity = new AtomicInteger();

        final AtomicInteger customerLimitExceeded = new AtomicInteger();

        final AtomicInteger errors = new AtomicInteger();

        final Set<UUID> orderIds = ConcurrentHashMap.newKeySet();

        final Queue<Throwable> errorDetails = new ConcurrentLinkedQueue<>();

        long duration;
    }

    private ConcurrentResult runConcurrent(int requests, int threads, IntFunction<OrderResponse> action) throws InterruptedException {

        ExecutorService executor = Executors.newFixedThreadPool(threads);

        CountDownLatch start = new CountDownLatch(1);

        CountDownLatch done = new CountDownLatch(requests);

        ConcurrentResult result = new ConcurrentResult();

        try {

            for (int i = 0; i < requests; i++) {

                final int index = i;

                executor.submit(() -> {

                    try {

                        start.await();

                        OrderResponse response = action.apply(index);

                        result.orderIds.add(response.id());

                        result.success.incrementAndGet();

                    } catch (BusinessException ex) {

                        switch (ex.getErrorCode()) {

                            case INSUFFICIENT_STOCK -> result.insufficientStock.incrementAndGet();

                            case FLASH_SALE_INSUFFICIENT_QUANTITY -> result.insufficientSaleQuantity.incrementAndGet();

                            case FLASH_SALE_LIMIT_EXCEEDED -> result.customerLimitExceeded.incrementAndGet();

                            default -> {
                                result.errors.incrementAndGet();
                                result.errorDetails.add(ex);
                            }
                        }

                    } catch (Exception ex) {

                        if (ex instanceof InterruptedException) {
                            Thread.currentThread().interrupt();
                        }

                        result.errors.incrementAndGet();
                        result.errorDetails.add(ex);

                    } finally {
                        done.countDown();
                    }
                });
            }

            long startTime = System.nanoTime();

            start.countDown();

            boolean completed = done.await(120, TimeUnit.SECONDS);

            result.duration = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startTime);

            assertTrue(completed, "Concurrent test timed out");

            return result;

        } finally {

            executor.shutdownNow();

            executor.awaitTermination(10, TimeUnit.SECONDS);
        }
    }

    private void printResult(String testName, int requests, TestData data, ConcurrentResult result) {

        InventoryResponse inventory = inventoryService.getByProductId(data.productId());

        FlashSaleResponse flashSale = flashSaleService.getById(data.flashSaleId());

        System.out.println("""
                
                ========================================
                        %s
                ========================================
                Total requests       : %d
                Success responses    : %d
                Insufficient stock   : %d
                Insufficient quota   : %d
                Customer limit       : %d
                System errors        : %d
                Unique order IDs     : %d
                DB orders            : %d
                DB inventory total   : %d
                DB inventory reserved: %d
                DB inventory available: %d
                DB sale total        : %d
                DB sale reserved     : %d
                DB sale available    : %d
                Duration             : %d ms
                ========================================
                """.formatted(testName, requests, result.success.get(), result.insufficientStock.get(), result.insufficientSaleQuantity.get(), result.customerLimitExceeded.get(), result.errors.get(), result.orderIds.size(), countOrders(data.flashSaleId()), inventory.totalStock(), inventory.reservedStock(), inventory.availableStock(), flashSale.totalQuantity(), flashSale.reservedQuantity(), flashSale.availableQuantity(), result.duration));

        result.errorDetails.stream().limit(5).forEach(Throwable::printStackTrace);
    }

    /**
     * Claims an order in an explicit transaction.
     *
     * OrderService.claimForPayment requires
     * an existing transaction.
     */
    private OrderResponse claimOrderForPayment(UUID orderId) {

        TransactionTemplate template =
                new TransactionTemplate(transactionManager);

        return template.execute(
                status -> orderService.claimForPayment(orderId)
        );
    }
}