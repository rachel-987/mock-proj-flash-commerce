package fstr.mock.flash_commerce.shared.pagination;

import fstr.mock.flash_commerce.shared.exception.BusinessException;
import fstr.mock.flash_commerce.shared.exception.ErrorCode;

public record PageQuery(int page, int size) {

    public PageQuery {
        if (page < 0 || size < 1 || size > 100) {
            throw new BusinessException(
                    ErrorCode.INVALID_REQUEST,
                    "Page must be >= 0 and size must be 1-100"
            );
        }
    }
}