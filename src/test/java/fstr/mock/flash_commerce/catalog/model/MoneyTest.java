package fstr.mock.flash_commerce.catalog.model;

import fstr.mock.flash_commerce.shared.exception.BusinessException;
import fstr.mock.flash_commerce.shared.exception.ErrorCode;

import fstr.mock.flash_commerce.shared.model.Money;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

class MoneyTest {

    @Test
    void shouldCreateValidMoney() {

        Money money = Money.of(
                new BigDecimal("20000000")
        );

        assertEquals(
                new BigDecimal("20000000"),
                money.amount()
        );

        assertTrue(money.isPositive());
    }

    @Test
    void shouldAllowZeroAmount() {

        Money money = Money.of(BigDecimal.ZERO);

        assertEquals(
                BigDecimal.ZERO,
                money.amount()
        );

        assertFalse(money.isPositive());
    }

    @Test
    void shouldRejectNegativeAmount() {

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> Money.of(new BigDecimal("-100"))
        );

        assertEquals(
                ErrorCode.INVALID_MONEY,
                exception.getErrorCode()
        );
    }

    @Test
    void shouldRejectNullAmount() {

        assertThrows(
                BusinessException.class,
                () -> Money.of(null)
        );
    }

    @Test
    void shouldRejectFractionalVnd() {

        assertThrows(
                BusinessException.class,
                () -> Money.of(new BigDecimal("100.50"))
        );
    }

    @Test
    void shouldNormalizeDecimalScale() {

        Money first = Money.of(
                new BigDecimal("100.00")
        );

        Money second = Money.of(
                new BigDecimal("100")
        );

        assertEquals(first, second);
    }

    @Test
    void shouldRejectAmountExceedingDatabasePrecision() {

        assertThrows(
                BusinessException.class,
                () -> Money.of(
                        new BigDecimal("10000000000000000000")
                )
        );
    }
}