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

    INVENTORY_CONFLICT("Inventory update conflict");
    private final String message;

    ErrorCode(String message) {
        this.message = message;
    }

    public String getMessage() {
        return message;
    }

}