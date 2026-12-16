package fstr.mock.flash_commerce.order.application.service;

import fstr.mock.flash_commerce.flashsale.application.dto.FlashSaleResponse;
import fstr.mock.flash_commerce.flashsale.application.service.FlashSaleService;

import fstr.mock.flash_commerce.inventory.application.service.InventoryService;

import fstr.mock.flash_commerce.order.application.dto.CreateOrderRequest;
import fstr.mock.flash_commerce.order.application.dto.OrderResponse;
import fstr.mock.flash_commerce.order.domain.model.Order;
import fstr.mock.flash_commerce.order.application.port.out.OrderRepository;
import fstr.mock.flash_commerce.order.application.port.out.DuplicateOrderKeyException;

import fstr.mock.flash_commerce.shared.exception.BusinessException;
import fstr.mock.flash_commerce.shared.exception.ErrorCode;
import fstr.mock.flash_commerce.shared.domain.model.Money;
import fstr.mock.flash_commerce.shared.application.pagination.PageQuery;
import fstr.mock.flash_commerce.shared.application.pagination.PageResult;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
public class OrderService {

    private final OrderRepository repository;

    private final FlashSaleService flashSaleService;

    private final InventoryService inventoryService;

    private final Clock clock;

    private final Duration paymentTimeout;

    private final TransactionTemplate transactionTemplate;

    public OrderService(OrderRepository repository, FlashSaleService flashSaleService, InventoryService inventoryService, Clock clock, PlatformTransactionManager transactionManager,

                        @Value("${app.order.payment-timeout:15m}") Duration paymentTimeout) {

        this.repository = repository;
        this.flashSaleService = flashSaleService;
        this.inventoryService = inventoryService;
        this.clock = clock;
        this.paymentTimeout = paymentTimeout;

        this.transactionTemplate = new TransactionTemplate(transactionManager);

        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    // ================================
    // CREATE ORDER
    // ================================

    @Transactional(propagation = Propagation.NEVER)
    public OrderResponse create(CreateOrderRequest request, String idempotencyKey) {

        validateRequest(request, idempotencyKey);

        try {

            return transactionTemplate.execute(status -> createInTransaction(request, idempotencyKey));

        } catch (DuplicateOrderKeyException ex) {

            return transactionTemplate.execute(status -> {

                Order existingOrder = findExistingOrder(request.customerId(), idempotencyKey).orElseThrow(() -> ex);

                return resolveExistingOrder(existingOrder, request);
            });
        }
    }

    /**
     * Claims an order before the external payment call.
     * <p>
     * Uses the same transaction as PaymentService TX1.
     * The order and payment claims must commit together.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public OrderResponse claimForPayment(UUID id) {

        // Acquire the same row lock used by
        // cancellation and expiration.
        Order order = findOrderForUpdate(id);

        Instant now = clock.instant();

        // Validate state and reservation deadline.
        order.startPayment(now);

        // Persist the claimed order.
        Order saved = repository.save(order);

        return OrderResponse.from(saved, now);
    }

    @Transactional
    public OrderResponse cancel(UUID id) {

        Order order = findOrderForUpdate(id);

        Instant now = clock.instant();

        // Idempotency: đơn đã hủy thì trả lại kết quả cũ.
        if (order.getStatus() == Order.Status.CANCELLED) {

            return OrderResponse.from(order, now);
        }

        order.cancel(now);

        releaseReservation(order);

        return OrderResponse.from(repository.save(order), now);
    }

    /**
     * Loads an order under a pessimistic write lock.
     * <p>
     * The lock remains held until the caller's
     * transaction commits or rolls back.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<OrderResponse> findForPayment(UUID id) {

        return repository.findByIdForUpdate(id)

                .map(order -> OrderResponse.from(order, clock.instant()));
    }

    /**
     * Completes a successfully charged order.
     * <p>
     * Order, flash sale and inventory changes must
     * participate in the same local transaction.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public OrderResponse completePayment(UUID id) {

        Order order = findOrderForUpdate(id);

        Instant now = clock.instant();

        // Idempotent completion.
        if (order.getStatus() == Order.Status.PAID) {

            return OrderResponse.from(order, now);
        }

        // Validate the domain transition before
        // changing inventory or flash sale counters.
        order.completePayment(now);

        // Preserve the existing reservation lock order:
        // Order -> FlashSale -> Inventory.
        flashSaleService.confirm(order.getFlashSaleId(), order.getQuantity());

        inventoryService.confirm(order.getProductId(), order.getQuantity());

        Order saved = repository.save(order);

        return OrderResponse.from(saved, now);
    }

    /**
     * Cancels an order after a definitive
     * gateway payment failure.
     * <p>
     * Never use this operation for UNKNOWN outcomes.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public OrderResponse failPayment(UUID id) {

        Order order = findOrderForUpdate(id);

        Instant now = clock.instant();

        // Idempotent compensation.
        if (order.getStatus() == Order.Status.CANCELLED) {

            return OrderResponse.from(order, now);
        }

        order.failPayment(now);

        releaseReservation(order);

        Order saved = repository.save(order);

        return OrderResponse.from(saved, now);
    }

    @Transactional
    public boolean expire(UUID id) {

        Order order = findOrderForUpdate(id);

        Instant now = clock.instant();

        if (order.getStatus() != Order.Status.PENDING_PAYMENT) {

            return false;
        }

        if (!order.isExpired(now)) {

            return false;
        }

        order.expire(now);

        releaseReservation(order);

        repository.save(order);

        return true;
    }


    private OrderResponse createInTransaction(CreateOrderRequest request, String idempotencyKey) {

        // 1. Fast path: existing order

        Optional<Order> existingOrder = findExistingOrder(request.customerId(), idempotencyKey);

        if (existingOrder.isPresent()) {

            return resolveExistingOrder(existingOrder.get(), request);
        }

        // 2. Lock Flash Sale Campaign

        FlashSaleResponse flashSale = flashSaleService.getByIdForUpdate(request.flashSaleId());

        // 3. Recheck Idempotency after acquiring lock

        existingOrder = findExistingOrder(request.customerId(), idempotencyKey);

        if (existingOrder.isPresent()) {

            return resolveExistingOrder(existingOrder.get(), request);
        }

        // 4. Validate Flash Sale

        if (!flashSale.active()) {
            throw new BusinessException(ErrorCode.FLASH_SALE_NOT_ACTIVE);
        }

        // 5. Validate customer purchase limit

        validateCustomerPurchaseLimit(request, flashSale);

        // 6. Reserve Flash Sale quantity

        flashSaleService.reserve(flashSale.id(), request.quantity());

        // 7. Reserve actual inventory

        inventoryService.reserve(flashSale.productId(), request.quantity());

        // 8. Create Order Aggregate

        Instant now = clock.instant();

        Order order = Order.create(request.customerId(), flashSale.id(), flashSale.productId(), idempotencyKey, request.quantity(), Money.of(flashSale.salePrice()), paymentTimeout, now);

        // 9. Persist Order

        Order savedOrder = repository.save(order);

        return OrderResponse.from(savedOrder, now);
    }

    // ================================
    // GET ORDER
    // ================================

    public OrderResponse getById(UUID id) {

        return OrderResponse.from(findOrder(id), clock.instant());
    }

    public PageResult<OrderResponse> findAll(PageQuery query) {

        return toResponsePage(repository.findAll(query));
    }

    public PageResult<OrderResponse> findByCustomerId(UUID customerId, PageQuery query) {

        return toResponsePage(repository.findByCustomerId(customerId, query));
    }

    public List<UUID> findExpiredOrderIds(int limit) {

        return repository.findExpiredOrderIds(clock.instant(), limit);
    }

    // ================================
    // VALIDATION
    // ================================

    private void validateRequest(CreateOrderRequest request, String idempotencyKey) {

        if (request == null || request.customerId() == null || request.flashSaleId() == null) {

            throw new BusinessException(ErrorCode.INVALID_REQUEST);
        }

        if (request.quantity() <= 0) {

            throw new BusinessException(ErrorCode.INVALID_ORDER_QUANTITY);
        }

        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 100) {

            throw new BusinessException(ErrorCode.INVALID_ORDER_IDEMPOTENCY_KEY);
        }
    }

    private void validateCustomerPurchaseLimit(CreateOrderRequest request, FlashSaleResponse flashSale) {

        long purchasedQuantity = repository.sumPurchasedQuantity(request.customerId(), flashSale.id());

        long remainingLimit = flashSale.maxPerCustomer() - purchasedQuantity;

        if (request.quantity() > remainingLimit) {

            throw new BusinessException(ErrorCode.FLASH_SALE_LIMIT_EXCEEDED);
        }
    }

    // ================================
    // IDEMPOTENCY
    // ================================

    private Optional<Order> findExistingOrder(UUID customerId, String idempotencyKey) {

        return repository.findByCustomerIdAndIdempotencyKey(customerId, idempotencyKey);
    }

    private OrderResponse resolveExistingOrder(Order existingOrder, CreateOrderRequest request) {

        boolean sameRequest = existingOrder.getFlashSaleId().equals(request.flashSaleId())

                && existingOrder.getQuantity() == request.quantity();

        if (!sameRequest) {

            throw new BusinessException(ErrorCode.ORDER_IDEMPOTENCY_CONFLICT);
        }

        return OrderResponse.from(existingOrder, clock.instant());
    }

    // ================================
    // HELPERS
    // ================================

    private Order findOrder(UUID id) {

        return repository.findById(id).orElseThrow(() -> new BusinessException(ErrorCode.ORDER_NOT_FOUND));
    }

    private PageResult<OrderResponse> toResponsePage(PageResult<Order> result) {

        Instant now = clock.instant();

        return new PageResult<>(result.content().stream().map(order -> OrderResponse.from(order, now)).toList(),

                result.page(), result.size(), result.totalElements(), result.totalPages());
    }

    private Order findOrderForUpdate(UUID id) {
        return repository.findByIdForUpdate(id).orElseThrow(() -> new BusinessException(ErrorCode.ORDER_NOT_FOUND));
    }

    private void releaseReservation(Order order) {

        flashSaleService.release(order.getFlashSaleId(), order.getQuantity());

        inventoryService.release(order.getProductId(), order.getQuantity());
    }

}