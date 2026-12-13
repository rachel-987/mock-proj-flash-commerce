package fstr.mock.flash_commerce.order.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.util.UUID;

public record CreateOrderRequest(

        @NotNull
        UUID customerId,

        @NotNull
        UUID flashSaleId,

        @Positive
        long quantity

) {
}