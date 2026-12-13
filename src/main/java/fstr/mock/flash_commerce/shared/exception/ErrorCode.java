package fstr.mock.flash_commerce.shared.exception;

public enum ErrorCode {

    INVALID_REQUEST("Invalid request"),

    INVALID_PRODUCT_NAME("Invalid product name"),

    INVALID_PRODUCT_DESCRIPTION("Invalid product description"),

    INVALID_PRODUCT_SKU("Invalid product SKU"),

    INVALID_PRODUCT_PRICE("Invalid product price"),

    INVALID_MONEY("Invalid money"),

    INVALID_PRODUCT_STATUS("Invalid product status"),

    PRODUCT_NOT_FOUND("Product not found"),

    DUPLICATE_PRODUCT_SKU("Product SKU already exists"),

    INTERNAL_SERVER_ERROR("Internal server error"),

    INVENTORY_NOT_FOUND("Inventory not found"),

    INVENTORY_ALREADY_EXISTS("Inventory already exists"),

    INVALID_STOCK_QUANTITY("Invalid stock quantity"),

    INSUFFICIENT_STOCK("Insufficient available stock"),

    INSUFFICIENT_RESERVED_STOCK("Insufficient reserved stock"),

    INVALID_INVENTORY_STATE("Invalid inventory state"),

    INVENTORY_CONFLICT("Inventory update conflict"),

    // Flash Sale errors

    FLASH_SALE_NOT_FOUND("Flash sale not found"),

    INVALID_FLASH_SALE_NAME("Invalid flash sale name"),

    INVALID_FLASH_SALE_PRICE("Invalid flash sale price"),

    INVALID_FLASH_SALE_TIME("Invalid flash sale time"),

    INVALID_FLASH_SALE_QUANTITY("Invalid flash sale quantity"),

    INVALID_FLASH_SALE_STATE("Invalid flash sale state"),

    FLASH_SALE_NOT_ACTIVE("Flash sale is not active"),

    FLASH_SALE_INSUFFICIENT_QUANTITY("Insufficient flash sale quantity"),

    FLASH_SALE_INSUFFICIENT_RESERVED("Insufficient reserved quantity"),

    FLASH_SALE_LIMIT_EXCEEDED("Flash sale purchase limit exceeded"),

    FLASH_SALE_PRODUCT_INACTIVE(
            "Product is inactive"
    ),

    ORDER_NOT_FOUND("Order not found"),

    INVALID_ORDER_STATE("Invalid order state"),

    INVALID_ORDER_QUANTITY("Invalid order quantity"),

    INVALID_ORDER_PRICE("Invalid order price"),

    INVALID_ORDER_TIME("Invalid order time"),

    INVALID_ORDER_IDEMPOTENCY_KEY("Invalid idempotency key"),

    ORDER_IDEMPOTENCY_CONFLICT("Idempotency key conflict"),

    ORDER_EXPIRED("Order payment expired"),;
    private final String message;

    ErrorCode(String message) {
        this.message = message;
    }

    public String getMessage() {
        return message;
    }

}