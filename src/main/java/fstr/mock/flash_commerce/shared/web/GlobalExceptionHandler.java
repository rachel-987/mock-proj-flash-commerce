package fstr.mock.flash_commerce.shared.web;

import fstr.mock.flash_commerce.shared.exception.BusinessException;
import fstr.mock.flash_commerce.shared.exception.ErrorCode;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.LinkedHashMap;
import java.util.Map;


@RestControllerAdvice   // Cho phép xử lý exception tập trung phát sinh trong quá trình xử lý REST API.
public class GlobalExceptionHandler {

    @ExceptionHandler(BusinessException.class)
    public ProblemDetail handleBusinessException(
            BusinessException ex
    ) {
        HttpStatus status = switch (ex.getErrorCode()) {

            case PRODUCT_NOT_FOUND,
                 INVENTORY_NOT_FOUND,
                 FLASH_SALE_NOT_FOUND -> HttpStatus.NOT_FOUND;

            case DUPLICATE_PRODUCT_SKU,
                 INVENTORY_ALREADY_EXISTS,
                 INSUFFICIENT_STOCK,
                 INSUFFICIENT_RESERVED_STOCK,
                 INVENTORY_CONFLICT,
                 INVALID_FLASH_SALE_STATE, FLASH_SALE_PRODUCT_INACTIVE,
                 FLASH_SALE_NOT_ACTIVE,
                 FLASH_SALE_INSUFFICIENT_QUANTITY,
                 FLASH_SALE_INSUFFICIENT_RESERVED,
                 FLASH_SALE_LIMIT_EXCEEDED -> HttpStatus.CONFLICT;

            case INTERNAL_SERVER_ERROR -> HttpStatus.INTERNAL_SERVER_ERROR;

            default -> HttpStatus.BAD_REQUEST;
        };

        ProblemDetail problem =
                ProblemDetail.forStatusAndDetail(
                        status,
                        ex.getMessage()
                );

        problem.setProperty(
                "code",
                ex.getErrorCode().name()
        );

        return problem;
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail handleValidationException(
            MethodArgumentNotValidException ex
    ) {
        Map<String, String> errors =
                new LinkedHashMap<>();

        ex.getBindingResult()
                .getFieldErrors()
                .forEach(error ->
                        errors.putIfAbsent(
                                error.getField(),
                                error.getDefaultMessage()
                        )
                );

        ProblemDetail problem =
                ProblemDetail.forStatusAndDetail(
                        HttpStatus.BAD_REQUEST,
                        "Request validation failed"
                );

        problem.setProperty(
                "code",
                ErrorCode.INVALID_REQUEST.name()
        );

        problem.setProperty("errors", errors);

        return problem;
    }
}