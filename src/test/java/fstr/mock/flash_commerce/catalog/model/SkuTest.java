package fstr.mock.flash_commerce.catalog.model;

import fstr.mock.flash_commerce.shared.exception.BusinessException;
import fstr.mock.flash_commerce.shared.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class SkuTest {

    @Test
    void shouldCreateValidSku() {

        Sku sku = Sku.of("IP001");

        assertEquals("IP001", sku.value());
    }

    @Test
    void shouldNormalizeSku() {

        Sku sku = Sku.of("  ip001  ");

        assertEquals("IP001", sku.value());
    }

    @Test
    void shouldCompareSkuByValue() {

        Sku first = Sku.of("ip001");
        Sku second = Sku.of("IP001");

        assertEquals(first, second);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            " ",
            "AB",
            "IP 001",
            "IP@001",
            "SP#123"
    })
    void shouldRejectInvalidSku(String input) {

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> Sku.of(input)
        );

        assertEquals(
                ErrorCode.INVALID_PRODUCT_SKU,
                exception.getErrorCode()
        );
    }

    @Test
    void shouldRejectSkuLongerThan50Characters() {

        String input = "A".repeat(51);

        assertThrows(
                BusinessException.class,
                () -> Sku.of(input)
        );
    }
}