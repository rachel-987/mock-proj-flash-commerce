package fstr.mock.flash_commerce.catalog.model;

import fstr.mock.flash_commerce.shared.exception.BusinessException;
import fstr.mock.flash_commerce.shared.exception.ErrorCode;

import java.math.BigDecimal;
import java.math.RoundingMode;

public record Money(BigDecimal amount) {

    public Money {
        if (amount == null || amount.signum() < 0) {
            throw new BusinessException(
                    ErrorCode.INVALID_MONEY
            );
        }

        try {
            amount = amount.setScale(
                    0,
                    RoundingMode.UNNECESSARY
            );
        } catch (ArithmeticException ex) {
            throw new BusinessException(
                    ErrorCode.INVALID_MONEY,
                    "VND must not contain fractional amounts"
            );
        }

        if (amount.precision() > 19) {
            throw new BusinessException(
                    ErrorCode.INVALID_MONEY,
                    "Amount exceeds maximum supported value"
            );
        }
    }

    public static Money of(BigDecimal amount) {
        return new Money(amount);
    }

    public boolean isPositive() {
        return amount.signum() > 0;
    }
}