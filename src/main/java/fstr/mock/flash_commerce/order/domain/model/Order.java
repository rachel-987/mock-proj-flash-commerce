package fstr.mock.flash_commerce.order.domain.model;

import fstr.mock.flash_commerce.shared.exception.BusinessException;
import fstr.mock.flash_commerce.shared.exception.ErrorCode;
import fstr.mock.flash_commerce.shared.domain.model.BaseEntity;
import fstr.mock.flash_commerce.shared.domain.model.Money;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

public class Order extends BaseEntity {
    public enum Status {
        PENDING_PAYMENT,
        PAYMENT_PROCESSING,
        PAID,
        CANCELLED,
        EXPIRED
    }

    private final UUID customerId;
    private final UUID flashSaleId;
    private final UUID productId;

    private final String idempotencyKey;

    private final long quantity;

    private final Money unitPrice;
    private final Money totalAmount;

    private Status status;

    private final Instant expiresAt;

    private Instant paidAt;

    private Order(
            UUID id,
            UUID customerId,
            UUID flashSaleId,
            UUID productId,
            String idempotencyKey,
            long quantity,
            Money unitPrice,
            Status status,
            Instant expiresAt,
            Instant paidAt,
            Instant createdAt,
            Instant updatedAt) {
        super(id, createdAt, updatedAt);

        if (customerId == null || flashSaleId == null || productId == null || status == null) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE);
        }

        validateIdempotencyKey(idempotencyKey);

        validateQuantity(quantity);

        validatePrice(unitPrice);

        validateTimeState(status, expiresAt, paidAt, createdAt, updatedAt);

        this.customerId = customerId;
        this.flashSaleId = flashSaleId;
        this.productId = productId;

        this.idempotencyKey = idempotencyKey;

        this.quantity = quantity;

        this.unitPrice = unitPrice;

        this.totalAmount = calculateTotalAmount(unitPrice, quantity);

        this.status = status;

        this.expiresAt = expiresAt;

        this.paidAt = paidAt;
    }

    public static Order create(
            UUID customerId,
            UUID flashSaleId,
            UUID productId,
            String idempotencyKey,
            long quantity,
            Money unitPrice,
            Duration paymentTimeout,
            Instant now) {
        if (paymentTimeout == null || paymentTimeout.isNegative() || paymentTimeout.isZero()) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_TIME);
        }

        return new Order(
                UUID.randomUUID(),
                customerId,
                flashSaleId,
                productId,
                idempotencyKey,
                quantity,
                unitPrice,
                Status.PENDING_PAYMENT,
                now.plus(paymentTimeout),
                null,
                now,
                now);
    }

    public static Order restore(
            UUID id,
            UUID customerId,
            UUID flashSaleId,
            UUID productId,
            String idempotencyKey,
            long quantity,
            Money unitPrice,
            Status status,
            Instant expiresAt,
            Instant paidAt,
            Instant createdAt,
            Instant updatedAt) {
        return new Order(
                id,
                customerId,
                flashSaleId,
                productId,
                idempotencyKey,
                quantity,
                unitPrice,
                status,
                expiresAt,
                paidAt,
                createdAt,
                updatedAt);
    }

    /**
     * Claims the order for payment processing.
     * <p>
     * Payment must start before the reservation expires.
     * Once claimed, normal cancellation and expiration
     * must not release the reservation.
     */
    public void startPayment(Instant now) {

        ensurePendingPayment();

        if (isExpired(now)) {
            throw new BusinessException(ErrorCode.ORDER_EXPIRED);
        }

        markUpdated(now);

        this.status = Status.PAYMENT_PROCESSING;
    }

    public void markPaid(Instant now) {

        ensurePendingPayment();

        if (isExpired(now)) {
            throw new BusinessException(ErrorCode.ORDER_EXPIRED);
        }

        markUpdated(now);

        this.status = Status.PAID;

        this.paidAt = now;
    }

    /**
     * Completes an already claimed payment.
     * <p>
     * The payment may complete after the original
     * reservation deadline because the order was claimed
     * before that deadline.
     */
    public void completePayment(Instant now) {

        ensurePaymentProcessing();

        markUpdated(now);

        this.status = Status.PAID;

        this.paidAt = now;
    }

    /**
     * Cancels an order after a definitive payment failure.
     * <p>
     * This method must not be called for a timeout
     * or an uncertain gateway outcome.
     * <p>
     * The application layer is responsible for releasing
     * inventory and flash sale reservations.
     */
    public void failPayment(Instant now) {

        ensurePaymentProcessing();

        markUpdated(now);

        this.status = Status.CANCELLED;
    }

    public void cancel(Instant now) {

        ensurePendingPayment();

        markUpdated(now);

        this.status = Status.CANCELLED;
    }

    public void expire(Instant now) {

        ensurePendingPayment();

        if (!isExpired(now)) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_TIME);
        }

        markUpdated(now);

        this.status = Status.EXPIRED;
    }

    public boolean isExpired(Instant now) {

        return status == Status.EXPIRED || (status == Status.PENDING_PAYMENT && !now.isBefore(expiresAt));
    }

    public boolean canPay(Instant now) {

        return status == Status.PENDING_PAYMENT && !isExpired(now);
    }

    private void ensurePendingPayment() {

        if (status != Status.PENDING_PAYMENT) {

            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE);
        }
    }

    private static void validateIdempotencyKey(String key) {
        if (key == null || key.isBlank() || key.length() > 100) {

            throw new BusinessException(ErrorCode.INVALID_ORDER_IDEMPOTENCY_KEY);
        }
    }

    private static void validateQuantity(long quantity) {

        if (quantity <= 0) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_QUANTITY);
        }
    }

    private static void validatePrice(Money unitPrice) {

        if (unitPrice == null || !unitPrice.isPositive()) {

            throw new BusinessException(ErrorCode.INVALID_ORDER_PRICE);
        }
    }

    private static Money calculateTotalAmount(Money unitPrice, long quantity) {
        BigDecimal amount = unitPrice.amount().multiply(BigDecimal.valueOf(quantity));

        return Money.of(amount);
    }

    private static void validateTimeState(
            Status status,
            Instant expiresAt,
            Instant paidAt,
            Instant createdAt,
            Instant updatedAt
    ) {

        if (expiresAt == null || !expiresAt.isAfter(createdAt)) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_TIME);
        }

        if (status == Status.PAID) {
            if (paidAt == null || paidAt.isBefore(createdAt) || paidAt.isAfter(updatedAt)) {
                throw new BusinessException(ErrorCode.INVALID_ORDER_STATE);
            }

        } else if (paidAt != null) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE);
        }

        if (status == Status.EXPIRED && updatedAt.isBefore(expiresAt)) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE);
        }
    }

    public boolean isPaymentProcessing() {
        return status == Status.PAYMENT_PROCESSING;
    }

    private void ensurePaymentProcessing() {
        if (!isPaymentProcessing()) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE);
        }
    }

    public UUID getCustomerId() {
        return customerId;
    }

    public UUID getFlashSaleId() {
        return flashSaleId;
    }

    public UUID getProductId() {
        return productId;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public long getQuantity() {
        return quantity;
    }

    public Money getUnitPrice() {
        return unitPrice;
    }

    public Money getTotalAmount() {
        return totalAmount;
    }

    public Status getStatus() {
        return status;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getPaidAt() {
        return paidAt;
    }
}