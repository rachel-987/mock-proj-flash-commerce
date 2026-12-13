package fstr.mock.flash_commerce.flashsale.model;

import fstr.mock.flash_commerce.shared.exception.BusinessException;
import fstr.mock.flash_commerce.shared.exception.ErrorCode;
import fstr.mock.flash_commerce.shared.model.BaseEntity;
import fstr.mock.flash_commerce.shared.model.Money;

import java.time.Instant;
import java.util.UUID;

public class FlashSale extends BaseEntity {

    public enum Status {
        DRAFT,
        PUBLISHED,
        ENDED,
        CANCELLED
    }

    private final UUID productId;

    private final String name;

    private final Money originalPrice;
    private final Money salePrice;

    private final long totalQuantity;
    private long reservedQuantity;
    private long soldQuantity;

    private final long maxPerCustomer;

    private final Instant startAt;
    private final Instant endAt;

    private Status status;

    private FlashSale(
            UUID id,
            UUID productId,
            String name,
            Money originalPrice,
            Money salePrice,
            long totalQuantity,
            long reservedQuantity,
            long soldQuantity,
            long maxPerCustomer,
            Instant startAt,
            Instant endAt,
            Status status,
            Instant createdAt,
            Instant updatedAt
    ) {
        super(id, createdAt, updatedAt);

        if (productId == null || status == null) {
            throw new BusinessException(
                    ErrorCode.INVALID_FLASH_SALE_STATE
            );
        }

        validateName(name);

        validatePrice(originalPrice, salePrice);

        validateTime(startAt, endAt);

        validateQuantityState(
                totalQuantity,
                reservedQuantity,
                soldQuantity,
                maxPerCustomer
        );

        this.productId = productId;
        this.name = name.trim();

        this.originalPrice = originalPrice;
        this.salePrice = salePrice;

        this.totalQuantity = totalQuantity;
        this.reservedQuantity = reservedQuantity;
        this.soldQuantity = soldQuantity;

        this.maxPerCustomer = maxPerCustomer;

        this.startAt = startAt;
        this.endAt = endAt;

        this.status = status;
    }

    public static FlashSale create(
            UUID productId,
            String name,
            Money originalPrice,
            Money salePrice,
            long totalQuantity,
            long maxPerCustomer,
            Instant startAt,
            Instant endAt,
            Instant now
    ) {
        if (startAt == null || !startAt.isAfter(now)) {
            throw new BusinessException(
                    ErrorCode.INVALID_FLASH_SALE_TIME
            );
        }

        return new FlashSale(
                UUID.randomUUID(),
                productId,
                name,
                originalPrice,
                salePrice,
                totalQuantity,
                0,
                0,
                maxPerCustomer,
                startAt,
                endAt,
                Status.DRAFT,
                now,
                now
        );
    }

    public static FlashSale restore(
            UUID id,
            UUID productId,
            String name,
            Money originalPrice,
            Money salePrice,
            long totalQuantity,
            long reservedQuantity,
            long soldQuantity,
            long maxPerCustomer,
            Instant startAt,
            Instant endAt,
            Status status,
            Instant createdAt,
            Instant updatedAt
    ) {
        return new FlashSale(
                id,
                productId,
                name,
                originalPrice,
                salePrice,
                totalQuantity,
                reservedQuantity,
                soldQuantity,
                maxPerCustomer,
                startAt,
                endAt,
                status,
                createdAt,
                updatedAt
        );
    }

    public void publish(Instant now) {

        if (status != Status.DRAFT) {
            throw new BusinessException(
                    ErrorCode.INVALID_FLASH_SALE_STATE
            );
        }

        if (!now.isBefore(startAt)) {
            throw new BusinessException(
                    ErrorCode.INVALID_FLASH_SALE_TIME
            );
        }

        markUpdated(now);

        status = Status.PUBLISHED;
    }

    public void cancel(Instant now) {

        if (status != Status.DRAFT
                && status != Status.PUBLISHED) {

            throw new BusinessException(
                    ErrorCode.INVALID_FLASH_SALE_STATE
            );
        }

        if (!now.isBefore(startAt)) {
            throw new BusinessException(
                    ErrorCode.INVALID_FLASH_SALE_TIME
            );
        }

        if (reservedQuantity > 0 || soldQuantity > 0) {
            throw new BusinessException(
                    ErrorCode.INVALID_FLASH_SALE_STATE
            );
        }

        markUpdated(now);

        status = Status.CANCELLED;
    }

    public void end(Instant now) {

        if (status != Status.PUBLISHED) {
            throw new BusinessException(
                    ErrorCode.INVALID_FLASH_SALE_STATE
            );
        }

        if (now.isBefore(endAt)) {
            throw new BusinessException(
                    ErrorCode.INVALID_FLASH_SALE_TIME
            );
        }

        markUpdated(now);

        status = Status.ENDED;
    }

    public boolean isActive(Instant now) {

        return status == Status.PUBLISHED
                && !now.isBefore(startAt)
                && now.isBefore(endAt);
    }

    public void reserve(long quantity, Instant now) {

        validateQuantity(quantity);

        if (!isActive(now)) {
            throw new BusinessException(
                    ErrorCode.FLASH_SALE_NOT_ACTIVE
            );
        }

        if (quantity > maxPerCustomer) {
            throw new BusinessException(
                    ErrorCode.FLASH_SALE_LIMIT_EXCEEDED
            );
        }

        if (quantity > getAvailableQuantity()) {
            throw new BusinessException(
                    ErrorCode.FLASH_SALE_INSUFFICIENT_QUANTITY
            );
        }

        markUpdated(now);

        reservedQuantity += quantity;
    }

    public void release(long quantity, Instant now) {

        validateQuantity(quantity);

        if (quantity > reservedQuantity) {
            throw new BusinessException(
                    ErrorCode.FLASH_SALE_INSUFFICIENT_RESERVED
            );
        }

        markUpdated(now);

        reservedQuantity -= quantity;
    }

    public void confirm(long quantity, Instant now) {

        validateQuantity(quantity);

        if (quantity > reservedQuantity) {
            throw new BusinessException(
                    ErrorCode.FLASH_SALE_INSUFFICIENT_RESERVED
            );
        }

        markUpdated(now);

        reservedQuantity -= quantity;
        soldQuantity += quantity;
    }

    private static void validateName(String name) {

        if (name == null
                || name.isBlank()
                || name.trim().length() > 255) {

            throw new BusinessException(
                    ErrorCode.INVALID_FLASH_SALE_NAME
            );
        }
    }

    private static void validatePrice(
            Money originalPrice,
            Money salePrice
    ) {
        if (originalPrice == null
                || salePrice == null
                || !originalPrice.isPositive()
                || !salePrice.isPositive()
                || salePrice.amount()
                .compareTo(originalPrice.amount()) >= 0) {

            throw new BusinessException(
                    ErrorCode.INVALID_FLASH_SALE_PRICE
            );
        }
    }

    private static void validateTime(
            Instant startAt,
            Instant endAt
    ) {
        if (startAt == null
                || endAt == null
                || !endAt.isAfter(startAt)) {

            throw new BusinessException(
                    ErrorCode.INVALID_FLASH_SALE_TIME
            );
        }
    }

    private static void validateQuantity(long quantity) {

        if (quantity <= 0) {
            throw new BusinessException(
                    ErrorCode.INVALID_FLASH_SALE_QUANTITY
            );
        }
    }

    private static void validateQuantityState(
            long totalQuantity,
            long reservedQuantity,
            long soldQuantity,
            long maxPerCustomer
    ) {
        if (totalQuantity <= 0
                || reservedQuantity < 0
                || soldQuantity < 0
                || reservedQuantity > totalQuantity
                || soldQuantity > totalQuantity - reservedQuantity
                || maxPerCustomer <= 0
                || maxPerCustomer > totalQuantity) {

            throw new BusinessException(
                    ErrorCode.INVALID_FLASH_SALE_QUANTITY
            );
        }
    }

    public long getAvailableQuantity() {
        return totalQuantity
                - reservedQuantity
                - soldQuantity;
    }

    public UUID getProductId() {
        return productId;
    }

    public String getName() {
        return name;
    }

    public Money getOriginalPrice() {
        return originalPrice;
    }

    public Money getSalePrice() {
        return salePrice;
    }

    public long getTotalQuantity() {
        return totalQuantity;
    }

    public long getReservedQuantity() {
        return reservedQuantity;
    }

    public long getSoldQuantity() {
        return soldQuantity;
    }

    public long getMaxPerCustomer() {
        return maxPerCustomer;
    }

    public Instant getStartAt() {
        return startAt;
    }

    public Instant getEndAt() {
        return endAt;
    }

    public Status getStatus() {
        return status;
    }
}