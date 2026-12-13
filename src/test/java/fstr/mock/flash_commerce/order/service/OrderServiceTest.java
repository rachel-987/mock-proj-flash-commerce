package fstr.mock.flash_commerce.order.service;

import fstr.mock.flash_commerce.flashsale.dto.FlashSaleResponse;
import fstr.mock.flash_commerce.flashsale.model.FlashSale;
import fstr.mock.flash_commerce.flashsale.service.FlashSaleService;

import fstr.mock.flash_commerce.inventory.service.InventoryService;

import fstr.mock.flash_commerce.order.dto.CreateOrderRequest;
import fstr.mock.flash_commerce.order.dto.OrderResponse;
import fstr.mock.flash_commerce.order.model.Order;
import fstr.mock.flash_commerce.order.repository.OrderRepository;
import fstr.mock.flash_commerce.order.repository.DuplicateOrderKeyException;

import fstr.mock.flash_commerce.shared.exception.BusinessException;
import fstr.mock.flash_commerce.shared.exception.ErrorCode;
import fstr.mock.flash_commerce.shared.model.Money;
import fstr.mock.flash_commerce.shared.pagination.PageQuery;
import fstr.mock.flash_commerce.shared.pagination.PageResult;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.mockito.Mock;
import org.mockito.InOrder;
import org.mockito.junit.jupiter.MockitoExtension;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

    private static final Instant NOW =
            Instant.parse("2026-12-20T05:30:00Z");

    private static final Instant START =
            NOW.minusSeconds(1800);

    private static final Instant END =
            NOW.plusSeconds(1800);

    private static final Duration PAYMENT_TIMEOUT =
            Duration.ofMinutes(15);

    private static final BigDecimal ORIGINAL_PRICE =
            new BigDecimal("18000000");

    private static final BigDecimal SALE_PRICE =
            new BigDecimal("12000000");

    private static final String IDEMPOTENCY_KEY =
            "REQ-ORDER-001";

    @Mock
    private OrderRepository repository;

    @Mock
    private FlashSaleService flashSaleService;

    @Mock
    private InventoryService inventoryService;

    @Mock
    private PlatformTransactionManager transactionManager;

    private OrderService service;

    private UUID customerId;
    private UUID flashSaleId;
    private UUID productId;

    private CreateOrderRequest request;

    private Order existingOrder;

    @BeforeEach
    void setUp() {

        customerId = UUID.randomUUID();
        flashSaleId = UUID.randomUUID();
        productId = UUID.randomUUID();

        Clock clock = Clock.fixed(
                NOW,
                ZoneOffset.UTC
        );

        service = new OrderService(
                repository,
                flashSaleService,
                inventoryService,
                clock,
                transactionManager,
                PAYMENT_TIMEOUT
        );

        request = new CreateOrderRequest(
                customerId,
                flashSaleId,
                1
        );

        existingOrder = Order.create(
                customerId,
                flashSaleId,
                productId,
                IDEMPOTENCY_KEY,
                1,
                Money.of(SALE_PRICE),
                PAYMENT_TIMEOUT,
                NOW
        );
    }

    // ================================
    // CREATE ORDER - HAPPY PATH
    // ================================

    @Test
    void shouldCreateOrderSuccessfully() {

        mockTransaction();

        mockNoExistingOrder();

        mockActiveFlashSale(1);

        mockPurchasedQuantity(0);

        mockSaveOrder();

        OrderResponse response = service.create(
                request,
                IDEMPOTENCY_KEY
        );

        assertNotNull(response.id());

        assertEquals(customerId, response.customerId());
        assertEquals(flashSaleId, response.flashSaleId());
        assertEquals(productId, response.productId());

        assertEquals(1, response.quantity());

        assertEquals(SALE_PRICE, response.unitPrice());
        assertEquals(SALE_PRICE, response.totalAmount());

        assertEquals(
                Order.Status.PENDING_PAYMENT,
                response.status()
        );

        assertEquals(
                NOW.plus(PAYMENT_TIMEOUT),
                response.expiresAt()
        );

        assertTrue(response.canPay());
        assertFalse(response.expired());
        assertNull(response.paidAt());

        verify(repository, times(2))
                .findByCustomerIdAndIdempotencyKey(
                        customerId,
                        IDEMPOTENCY_KEY
                );

        verify(flashSaleService)
                .getByIdForUpdate(flashSaleId);

        verify(repository)
                .sumPurchasedQuantity(
                        customerId,
                        flashSaleId
                );

        verify(flashSaleService)
                .reserve(flashSaleId, 1);

        verify(inventoryService)
                .reserve(productId, 1);

        verify(repository)
                .save(any(Order.class));

        verify(transactionManager)
                .commit(any(TransactionStatus.class));

        verify(transactionManager, never())
                .rollback(any(TransactionStatus.class));

        // Kiểm tra đúng thứ tự xử lý nghiệp vụ

        InOrder inOrder = inOrder(
                flashSaleService,
                inventoryService,
                repository
        );

        inOrder.verify(flashSaleService)
                .getByIdForUpdate(flashSaleId);

        inOrder.verify(repository)
                .sumPurchasedQuantity(
                        customerId,
                        flashSaleId
                );

        inOrder.verify(flashSaleService)
                .reserve(flashSaleId, 1);

        inOrder.verify(inventoryService)
                .reserve(productId, 1);

        inOrder.verify(repository)
                .save(any(Order.class));
    }

    // ================================
    // FLASH SALE VALIDATION
    // ================================

    @Test
    void shouldRejectWhenFlashSaleNotFound() {

        mockTransaction();

        mockNoExistingOrder();

        when(flashSaleService.getByIdForUpdate(
                flashSaleId
        )).thenThrow(new BusinessException(
                ErrorCode.FLASH_SALE_NOT_FOUND
        ));

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.create(
                        request,
                        IDEMPOTENCY_KEY
                )
        );

        assertEquals(
                ErrorCode.FLASH_SALE_NOT_FOUND,
                ex.getErrorCode()
        );

        verifyNoInteractions(inventoryService);

        verify(repository, never())
                .save(any(Order.class));

        verifyRollback();
    }

    @Test
    void shouldRejectWhenFlashSaleNotActive() {

        mockTransaction();

        mockNoExistingOrder();

        when(flashSaleService.getByIdForUpdate(
                flashSaleId
        )).thenReturn(
                createFlashSaleResponse(false, 1)
        );

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.create(
                        request,
                        IDEMPOTENCY_KEY
                )
        );

        assertEquals(
                ErrorCode.FLASH_SALE_NOT_ACTIVE,
                ex.getErrorCode()
        );

        verify(flashSaleService, never())
                .reserve(any(UUID.class), anyLong());

        verifyNoInteractions(inventoryService);

        verify(repository, never())
                .save(any(Order.class));

        verifyRollback();
    }

    // ================================
    // CUSTOMER PURCHASE LIMIT
    // ================================

    @Test
    void shouldRejectWhenCustomerLimitReached() {

        mockTransaction();

        mockNoExistingOrder();

        mockActiveFlashSale(1);

        mockPurchasedQuantity(1);

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.create(
                        request,
                        IDEMPOTENCY_KEY
                )
        );

        assertEquals(
                ErrorCode.FLASH_SALE_LIMIT_EXCEEDED,
                ex.getErrorCode()
        );

        verify(flashSaleService, never())
                .reserve(any(UUID.class), anyLong());

        verifyNoInteractions(inventoryService);

        verify(repository, never())
                .save(any(Order.class));

        verifyRollback();
    }

    @Test
    void shouldRejectWhenQuantityExceedsRemainingLimit() {

        mockTransaction();

        mockNoExistingOrder();

        // Giới hạn 5, khách đã mua 4

        mockActiveFlashSale(5);

        mockPurchasedQuantity(4);

        // Khách muốn mua thêm 2

        CreateOrderRequest newRequest =
                new CreateOrderRequest(
                        customerId,
                        flashSaleId,
                        2
                );

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.create(
                        newRequest,
                        IDEMPOTENCY_KEY
                )
        );

        assertEquals(
                ErrorCode.FLASH_SALE_LIMIT_EXCEEDED,
                ex.getErrorCode()
        );

        verify(flashSaleService, never())
                .reserve(any(UUID.class), anyLong());

        verifyNoInteractions(inventoryService);

        verify(repository, never())
                .save(any(Order.class));

        verifyRollback();
    }

    // ================================
    // STOCK VALIDATION & ROLLBACK
    // ================================

    @Test
    void shouldRejectWhenFlashSaleQuantityExhausted() {

        mockTransaction();

        mockNoExistingOrder();

        mockActiveFlashSale(1);

        mockPurchasedQuantity(0);

        when(flashSaleService.reserve(
                flashSaleId,
                1
        )).thenThrow(new BusinessException(
                ErrorCode.FLASH_SALE_INSUFFICIENT_QUANTITY
        ));

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.create(
                        request,
                        IDEMPOTENCY_KEY
                )
        );

        assertEquals(
                ErrorCode.FLASH_SALE_INSUFFICIENT_QUANTITY,
                ex.getErrorCode()
        );

        verifyNoInteractions(inventoryService);

        verify(repository, never())
                .save(any(Order.class));

        verifyRollback();
    }

    @Test
    void shouldRollbackWhenInventoryInsufficient() {

        mockTransaction();

        mockNoExistingOrder();

        mockActiveFlashSale(1);

        mockPurchasedQuantity(0);

        when(inventoryService.reserve(
                productId,
                1
        )).thenThrow(new BusinessException(
                ErrorCode.INSUFFICIENT_STOCK
        ));

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.create(
                        request,
                        IDEMPOTENCY_KEY
                )
        );

        assertEquals(
                ErrorCode.INSUFFICIENT_STOCK,
                ex.getErrorCode()
        );

        verify(flashSaleService)
                .reserve(flashSaleId, 1);

        verify(inventoryService)
                .reserve(productId, 1);

        verify(repository, never())
                .save(any(Order.class));

        verifyRollback();
    }

    // ================================
    // IDEMPOTENCY
    // ================================

    @Test
    void shouldReturnExistingOrderWhenRequestRepeated() {

        mockTransaction();

        mockExistingOrder();

        OrderResponse response = service.create(
                request,
                IDEMPOTENCY_KEY
        );

        assertEquals(
                existingOrder.getId(),
                response.id()
        );

        verify(repository)
                .findByCustomerIdAndIdempotencyKey(
                        customerId,
                        IDEMPOTENCY_KEY
                );

        verifyNoInteractions(flashSaleService);

        verifyNoInteractions(inventoryService);

        verify(repository, never())
                .save(any(Order.class));

        verify(transactionManager)
                .commit(any(TransactionStatus.class));
    }

    @Test
    void shouldRejectSameKeyWithDifferentQuantity() {

        mockTransaction();

        mockExistingOrder();

        CreateOrderRequest differentRequest =
                new CreateOrderRequest(
                        customerId,
                        flashSaleId,
                        2
                );

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.create(
                        differentRequest,
                        IDEMPOTENCY_KEY
                )
        );

        assertEquals(
                ErrorCode.ORDER_IDEMPOTENCY_CONFLICT,
                ex.getErrorCode()
        );

        verifyNoInteractions(flashSaleService);

        verifyNoInteractions(inventoryService);

        verify(repository, never())
                .save(any(Order.class));

        verifyRollback();
    }

    @Test
    void shouldRejectSameKeyWithDifferentFlashSale() {

        mockTransaction();

        mockExistingOrder();

        CreateOrderRequest differentRequest =
                new CreateOrderRequest(
                        customerId,
                        UUID.randomUUID(),
                        1
                );

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.create(
                        differentRequest,
                        IDEMPOTENCY_KEY
                )
        );

        assertEquals(
                ErrorCode.ORDER_IDEMPOTENCY_CONFLICT,
                ex.getErrorCode()
        );

        verifyNoInteractions(flashSaleService);

        verifyNoInteractions(inventoryService);

        verify(repository, never())
                .save(any(Order.class));

        verifyRollback();
    }

    @Test
    void shouldReturnExistingOrderAfterAcquiringLock() {

        mockTransaction();

        mockActiveFlashSale(1);

        when(repository
                .findByCustomerIdAndIdempotencyKey(
                        customerId,
                        IDEMPOTENCY_KEY
                ))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(existingOrder));

        OrderResponse response = service.create(
                request,
                IDEMPOTENCY_KEY
        );

        assertEquals(
                existingOrder.getId(),
                response.id()
        );

        verify(repository, times(2))
                .findByCustomerIdAndIdempotencyKey(
                        customerId,
                        IDEMPOTENCY_KEY
                );

        verify(flashSaleService)
                .getByIdForUpdate(flashSaleId);

        verify(repository, never())
                .sumPurchasedQuantity(
                        any(UUID.class),
                        any(UUID.class)
                );

        verify(flashSaleService, never())
                .reserve(any(UUID.class), anyLong());

        verifyNoInteractions(inventoryService);

        verify(repository, never())
                .save(any(Order.class));
    }

    @Test
    void shouldReturnExistingOrderAfterDuplicateKeyViolation() {

        mockTransaction();

        mockActiveFlashSale(1);

        mockPurchasedQuantity(0);

        when(repository
                .findByCustomerIdAndIdempotencyKey(
                        customerId,
                        IDEMPOTENCY_KEY
                ))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(existingOrder));

        when(repository.save(any(Order.class)))
                .thenThrow(
                        new DuplicateOrderKeyException(
                                new RuntimeException(
                                        "Duplicate key"
                                )
                        )
                );

        OrderResponse response = service.create(
                request,
                IDEMPOTENCY_KEY
        );

        assertEquals(
                existingOrder.getId(),
                response.id()
        );

        verify(repository, times(3))
                .findByCustomerIdAndIdempotencyKey(
                        customerId,
                        IDEMPOTENCY_KEY
                );

        verify(transactionManager, times(2))
                .getTransaction(
                        any(TransactionDefinition.class)
                );

        verify(transactionManager, times(1))
                .rollback(any(TransactionStatus.class));

        verify(transactionManager, times(1))
                .commit(any(TransactionStatus.class));

        InOrder inOrder = inOrder(transactionManager);

        inOrder.verify(transactionManager)
                .getTransaction(
                        any(TransactionDefinition.class)
                );

        inOrder.verify(transactionManager)
                .rollback(any(TransactionStatus.class));

        inOrder.verify(transactionManager)
                .getTransaction(
                        any(TransactionDefinition.class)
                );

        inOrder.verify(transactionManager)
                .commit(any(TransactionStatus.class));
    }

    // ================================
    // REQUEST VALIDATION
    // ================================

    @Test
    void shouldRejectZeroQuantity() {

        CreateOrderRequest invalidRequest =
                new CreateOrderRequest(
                        customerId,
                        flashSaleId,
                        0
                );

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.create(
                        invalidRequest,
                        IDEMPOTENCY_KEY
                )
        );

        assertEquals(
                ErrorCode.INVALID_ORDER_QUANTITY,
                ex.getErrorCode()
        );

        verifyNoInteractions(
                repository,
                flashSaleService,
                inventoryService,
                transactionManager
        );
    }

    @Test
    void shouldRejectEmptyIdempotencyKey() {

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.create(request, "")
        );

        assertEquals(
                ErrorCode.INVALID_ORDER_IDEMPOTENCY_KEY,
                ex.getErrorCode()
        );

        verifyNoInteractions(
                repository,
                flashSaleService,
                inventoryService,
                transactionManager
        );
    }

    // ================================
    // GET ORDER
    // ================================

    @Test
    void shouldGetOrderById() {

        when(repository.findById(
                existingOrder.getId()
        )).thenReturn(Optional.of(existingOrder));

        OrderResponse response =
                service.getById(existingOrder.getId());

        assertEquals(
                existingOrder.getId(),
                response.id()
        );

        assertEquals(customerId, response.customerId());

        assertEquals(
                Order.Status.PENDING_PAYMENT,
                response.status()
        );
    }

    @Test
    void shouldRejectWhenOrderNotFound() {

        UUID orderId = UUID.randomUUID();

        when(repository.findById(orderId))
                .thenReturn(Optional.empty());

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.getById(orderId)
        );

        assertEquals(
                ErrorCode.ORDER_NOT_FOUND,
                ex.getErrorCode()
        );
    }

    @Test
    void shouldFindAllOrders() {

        PageQuery query = new PageQuery(0, 20);

        PageResult<Order> page = new PageResult<>(
                List.of(existingOrder),
                0,
                20,
                1,
                1
        );

        when(repository.findAll(query))
                .thenReturn(page);

        PageResult<OrderResponse> result =
                service.findAll(query);

        assertEquals(1, result.content().size());

        assertEquals(1, result.totalElements());

        assertEquals(
                existingOrder.getId(),
                result.content().getFirst().id()
        );

        verify(repository).findAll(query);
    }

    @Test
    void shouldFindOrdersByCustomerId() {

        PageQuery query = new PageQuery(0, 20);

        PageResult<Order> page = new PageResult<>(
                List.of(existingOrder),
                0,
                20,
                1,
                1
        );

        when(repository.findByCustomerId(
                customerId,
                query
        )).thenReturn(page);

        PageResult<OrderResponse> result =
                service.findByCustomerId(
                        customerId,
                        query
                );

        assertEquals(1, result.content().size());

        assertEquals(
                customerId,
                result.content().getFirst().customerId()
        );

        verify(repository).findByCustomerId(
                customerId,
                query
        );
    }

    // ========================================
// CANCEL ORDER
// ========================================

    // TC19 - Cancel thành công và release hàng
    @Test
    void shouldCancelOrderAndReleaseReservation() {

        when(repository.findByIdForUpdate(
                existingOrder.getId()
        )).thenReturn(Optional.of(existingOrder));

        mockSaveOrder();

        OrderResponse response =
                service.cancel(existingOrder.getId());

        assertEquals(
                Order.Status.CANCELLED,
                response.status()
        );

        assertFalse(response.canPay());

        InOrder inOrder = inOrder(
                repository,
                flashSaleService,
                inventoryService
        );

        inOrder.verify(repository)
                .findByIdForUpdate(existingOrder.getId());

        inOrder.verify(flashSaleService)
                .release(flashSaleId, 1);

        inOrder.verify(inventoryService)
                .release(productId, 1);

        inOrder.verify(repository)
                .save(existingOrder);
    }

    // TC20 - Cancel nhiều lần không release trùng
    @Test
    void shouldNotReleaseAgainWhenAlreadyCancelled() {

        existingOrder.cancel(NOW);

        when(repository.findByIdForUpdate(
                existingOrder.getId()
        )).thenReturn(Optional.of(existingOrder));

        OrderResponse response =
                service.cancel(existingOrder.getId());

        assertEquals(
                Order.Status.CANCELLED,
                response.status()
        );

        verifyNoInteractions(flashSaleService);
        verifyNoInteractions(inventoryService);

        verify(repository, never())
                .save(any(Order.class));
    }

    // TC21 - Không cho Cancel Order đã thanh toán
    @Test
    void shouldRejectCancellingPaidOrder() {

        existingOrder.markPaid(NOW);

        when(repository.findByIdForUpdate(
                existingOrder.getId()
        )).thenReturn(Optional.of(existingOrder));

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.cancel(existingOrder.getId())
        );

        assertEquals(
                ErrorCode.INVALID_ORDER_STATE,
                ex.getErrorCode()
        );

        verifyNoInteractions(flashSaleService);
        verifyNoInteractions(inventoryService);

        verify(repository, never())
                .save(any(Order.class));
    }

// ========================================
// EXPIRE ORDER
// ========================================

    // TC22 - Không expire trước deadline
    @Test
    void shouldNotExpireOrderBeforeDeadline() {

        when(repository.findByIdForUpdate(
                existingOrder.getId()
        )).thenReturn(Optional.of(existingOrder));

        boolean result =
                service.expire(existingOrder.getId());

        assertFalse(result);

        assertEquals(
                Order.Status.PENDING_PAYMENT,
                existingOrder.getStatus()
        );

        verifyNoInteractions(flashSaleService);
        verifyNoInteractions(inventoryService);

        verify(repository, never())
                .save(any(Order.class));
    }

    // TC23 - Expire thành công và release hàng
    @Test
    void shouldExpireOrderAndReleaseReservation() {

        Clock expiredClock = Clock.fixed(
                NOW.plus(PAYMENT_TIMEOUT),
                ZoneOffset.UTC
        );

        service = new OrderService(
                repository,
                flashSaleService,
                inventoryService,
                expiredClock,
                transactionManager,
                PAYMENT_TIMEOUT
        );

        when(repository.findByIdForUpdate(
                existingOrder.getId()
        )).thenReturn(Optional.of(existingOrder));

        mockSaveOrder();

        boolean result =
                service.expire(existingOrder.getId());

        assertTrue(result);

        assertEquals(
                Order.Status.EXPIRED,
                existingOrder.getStatus()
        );

        InOrder inOrder = inOrder(
                repository,
                flashSaleService,
                inventoryService
        );

        inOrder.verify(repository)
                .findByIdForUpdate(existingOrder.getId());

        inOrder.verify(flashSaleService)
                .release(flashSaleId, 1);

        inOrder.verify(inventoryService)
                .release(productId, 1);

        inOrder.verify(repository)
                .save(existingOrder);
    }

    // TC24 - Không expire Order đã Cancel
    @Test
    void shouldSkipExpirationWhenOrderCancelled() {

        existingOrder.cancel(NOW);

        when(repository.findByIdForUpdate(
                existingOrder.getId()
        )).thenReturn(Optional.of(existingOrder));

        boolean result =
                service.expire(existingOrder.getId());

        assertFalse(result);

        assertEquals(
                Order.Status.CANCELLED,
                existingOrder.getStatus()
        );

        verifyNoInteractions(flashSaleService);
        verifyNoInteractions(inventoryService);

        verify(repository, never())
                .save(any(Order.class));
    }

    // TC25 - Không expire lại Order đã Expired
    @Test
    void shouldSkipExpirationWhenAlreadyExpired() {

        Instant expiresAt =
                NOW.plus(PAYMENT_TIMEOUT);

        existingOrder.expire(expiresAt);

        service = new OrderService(
                repository,
                flashSaleService,
                inventoryService,
                Clock.fixed(expiresAt, ZoneOffset.UTC),
                transactionManager,
                PAYMENT_TIMEOUT
        );

        when(repository.findByIdForUpdate(
                existingOrder.getId()
        )).thenReturn(Optional.of(existingOrder));

        assertFalse(
                service.expire(existingOrder.getId())
        );

        assertEquals(
                Order.Status.EXPIRED,
                existingOrder.getStatus()
        );

        verifyNoInteractions(flashSaleService);
        verifyNoInteractions(inventoryService);

        verify(repository, never())
                .save(any(Order.class));
    }

    // ================================
    // HELPERS
    // ================================

    private void mockTransaction() {

        when(transactionManager.getTransaction(
                any(TransactionDefinition.class)
        )).thenAnswer(invocation ->
                new SimpleTransactionStatus()
        );
    }

    private void mockNoExistingOrder() {

        when(repository
                .findByCustomerIdAndIdempotencyKey(
                        customerId,
                        IDEMPOTENCY_KEY
                ))
                .thenReturn(Optional.empty());
    }

    private void mockExistingOrder() {

        when(repository
                .findByCustomerIdAndIdempotencyKey(
                        customerId,
                        IDEMPOTENCY_KEY
                ))
                .thenReturn(Optional.of(existingOrder));
    }

    private void mockActiveFlashSale(
            long maxPerCustomer
    ) {

        when(flashSaleService.getByIdForUpdate(
                flashSaleId
        )).thenReturn(
                createFlashSaleResponse(
                        true,
                        maxPerCustomer
                )
        );
    }

    private void mockPurchasedQuantity(
            long quantity
    ) {

        when(repository.sumPurchasedQuantity(
                customerId,
                flashSaleId
        )).thenReturn(quantity);
    }

    private void mockSaveOrder() {

        when(repository.save(any(Order.class)))
                .thenAnswer(invocation ->
                        invocation.getArgument(0)
                );
    }

    private void verifyRollback() {

        verify(transactionManager)
                .rollback(any(TransactionStatus.class));

        verify(transactionManager, never())
                .commit(any(TransactionStatus.class));
    }

    private FlashSaleResponse createFlashSaleResponse(
            boolean active,
            long maxPerCustomer
    ) {

        return new FlashSaleResponse(
                flashSaleId,
                productId,
                "Samsung Super Flash Sale",

                ORIGINAL_PRICE,
                SALE_PRICE,

                50,
                0,
                0,
                50,

                maxPerCustomer,

                START,
                END,

                active
                        ? FlashSale.Status.PUBLISHED
                        : FlashSale.Status.DRAFT,

                active,

                START.minusSeconds(3600),
                START.minusSeconds(3600)
        );
    }
}