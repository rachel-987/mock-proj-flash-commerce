package fstr.mock.flash_commerce.catalog.model;

import fstr.mock.flash_commerce.shared.exception.BusinessException;
import fstr.mock.flash_commerce.shared.exception.ErrorCode;

import java.util.Locale;

public record Sku(String value) {

    public Sku {
        if (value == null || value.isBlank()) {
            throw new BusinessException(
                    ErrorCode.INVALID_PRODUCT_SKU
            );
        }

        value = value.trim()
                .toUpperCase(Locale.ROOT);

        if (!value.matches("[A-Z0-9_-]{3,50}")) {
            throw new BusinessException(
                    ErrorCode.INVALID_PRODUCT_SKU,
                    "SKU must contain 3-50 valid characters"
            );
        }
    }

    public static Sku of(String value) {
        return new Sku(value);
    }
}