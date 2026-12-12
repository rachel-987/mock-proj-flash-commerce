package fstr.mock.flash_commerce.inventory.model;

import fstr.mock.flash_commerce.shared.exception.BusinessException;
import fstr.mock.flash_commerce.shared.exception.ErrorCode;
import fstr.mock.flash_commerce.shared.model.BaseEntity;

import java.time.Instant;
import java.util.UUID;

public class Inventory extends BaseEntity {

    private final UUID productId;

    private long totalStock;

    private long reservedStock;

    private final Long version;

    private Inventory(
            UUID id,
            UUID productId,
            long totalStock,
            long reservedStock,
            Instant createdAt,
            Instant updatedAt,
            Long version
    ) {
        super(id, createdAt, updatedAt);

        if (productId == null) {
            throw new BusinessException(ErrorCode.INVALID_INVENTORY_STATE);
        }

        validateStockState(totalStock, reservedStock);

        this.productId = productId;
        this.totalStock = totalStock;
        this.reservedStock = reservedStock;
        this.version = version;
    }

    public static Inventory create(
            UUID productId,
            long initialStock,
            Instant now
    ) {
        return new Inventory(
                UUID.randomUUID(),
                productId,
                initialStock,
                0,
                now,
                now,
                null
        );
    }

    public static Inventory restore(
            UUID id,
            UUID productId,
            long totalStock,
            long reservedStock,
            Instant createdAt,
            Instant updatedAt,
            Long version
    ) {
        return new Inventory(
                id,
                productId,
                totalStock,
                reservedStock,
                createdAt,
                updatedAt,
                version
        );
    }

    public void restock(long quantity, Instant now) {

        validateQuantity(quantity);

        long newTotalStock;

        try {
            newTotalStock = Math.addExact(totalStock, quantity);
        } catch (ArithmeticException ex) {
            throw new BusinessException(
                    ErrorCode.INVALID_STOCK_QUANTITY,
                    "Stock quantity exceeds maximum value"
            );
        }

        markUpdated(now);

        totalStock = newTotalStock;
    }

    public void reserve(long quantity, Instant now) {

        validateQuantity(quantity);

        if (quantity > getAvailableStock()) {
            throw new BusinessException(
                    ErrorCode.INSUFFICIENT_STOCK
            );
        }

        markUpdated(now);

        reservedStock += quantity;
    }

    public void release(long quantity, Instant now) {

        validateQuantity(quantity);

        if (quantity > reservedStock) {
            throw new BusinessException(
                    ErrorCode.INSUFFICIENT_RESERVED_STOCK
            );
        }

        markUpdated(now);

        reservedStock -= quantity;
    }

    public void confirm(long quantity, Instant now) {

        validateQuantity(quantity);

        if (quantity > reservedStock) {
            throw new BusinessException(
                    ErrorCode.INSUFFICIENT_RESERVED_STOCK
            );
        }

        markUpdated(now);

        totalStock -= quantity;
        reservedStock -= quantity;
    }

    private static void validateQuantity(long quantity) {

        if (quantity <= 0) {
            throw new BusinessException(
                    ErrorCode.INVALID_STOCK_QUANTITY
            );
        }
    }

    private static void validateStockState(
            long totalStock,
            long reservedStock
    ) {
        if (totalStock < 0
                || reservedStock < 0
                || reservedStock > totalStock) {

            throw new BusinessException(
                    ErrorCode.INVALID_INVENTORY_STATE
            );
        }
    }

    public UUID getProductId() {
        return productId;
    }

    public long getTotalStock() {
        return totalStock;
    }

    public long getReservedStock() {
        return reservedStock;
    }

    public long getAvailableStock() {
        return totalStock - reservedStock;
    }

    public Long getVersion() {
        return version;
    }
}