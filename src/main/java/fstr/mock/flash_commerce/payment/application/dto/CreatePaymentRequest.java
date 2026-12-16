package fstr.mock.flash_commerce.payment.application.dto;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

/**
 * Client request for paying an existing order.
 * <p>
 * The client must not provide the payment amount.
 */
public record CreatePaymentRequest(@NotNull UUID orderId) {
}