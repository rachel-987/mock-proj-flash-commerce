package fstr.mock.flash_commerce.shared.infrastructure.web;

import fstr.mock.flash_commerce.shared.exception.BusinessException;
import fstr.mock.flash_commerce.shared.exception.ErrorCode;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import fstr.mock.flash_commerce.payment.exception.PaymentException;

import java.util.LinkedHashMap;
import java.util.Map;


@RestControllerAdvice   // Cho phép xử lý exception tập trung phát sinh trong quá trình xử lý REST API.
public class GlobalExceptionHandler {

    @ExceptionHandler(PaymentException.class)
    public ProblemDetail handlePaymentException(PaymentException ex) {

        HttpStatus status = switch (ex.getCode()) {

            case ORDER_NOT_FOUND,
                 PAYMENT_NOT_FOUND -> HttpStatus.NOT_FOUND;

            case ORDER_NOT_PAYABLE,
                 PAYMENT_AMOUNT_MISMATCH,
                 PAYMENT_CONFLICT -> HttpStatus.CONFLICT;

            case ACTIVE_TRANSACTION_NOT_ALLOWED,
                 INVALID_ORDER_SNAPSHOT -> HttpStatus.INTERNAL_SERVER_ERROR;
        };

        String detail = status == HttpStatus.INTERNAL_SERVER_ERROR ? "Internal payment processing error" : ex.getMessage();

        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);

        problem.setProperty("code", ex.getCode().name());

        return problem;
    }

    @ExceptionHandler(BusinessException.class)
    public ProblemDetail handleBusinessException(BusinessException ex) {
        HttpStatus status = switch (ex.getErrorCode()) {

            case PRODUCT_NOT_FOUND,
                 INVENTORY_NOT_FOUND,
                 FLASH_SALE_NOT_FOUND,
                 ORDER_NOT_FOUND -> HttpStatus.NOT_FOUND;

            case DUPLICATE_PRODUCT_SKU,
                 INVENTORY_ALREADY_EXISTS,
                 INSUFFICIENT_STOCK,
                 INSUFFICIENT_RESERVED_STOCK,
                 INVENTORY_CONFLICT,
                 INVALID_FLASH_SALE_STATE,
                 FLASH_SALE_PRODUCT_INACTIVE,
                 FLASH_SALE_NOT_ACTIVE,
                 FLASH_SALE_INSUFFICIENT_QUANTITY,
                 FLASH_SALE_INSUFFICIENT_RESERVED,
                 FLASH_SALE_LIMIT_EXCEEDED,
                 INVALID_ORDER_STATE,
                 ORDER_EXPIRED,
                 ORDER_IDEMPOTENCY_CONFLICT-> HttpStatus.CONFLICT;

            case INTERNAL_SERVER_ERROR -> HttpStatus.INTERNAL_SERVER_ERROR;

            default -> HttpStatus.BAD_REQUEST;
        };

        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, ex.getMessage());

        problem.setProperty("code", ex.getErrorCode().name());

        return problem;
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail handleValidationException(MethodArgumentNotValidException ex) {
        Map<String, String> errors = new LinkedHashMap<>();

        ex.getBindingResult().getFieldErrors().forEach(error -> errors.putIfAbsent(error.getField(), error.getDefaultMessage()));

        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Request validation failed");

        problem.setProperty("code", ErrorCode.INVALID_REQUEST.name());

        problem.setProperty("errors", errors);

        return problem;
    }
}