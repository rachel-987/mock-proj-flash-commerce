package fstr.mock.flash_commerce.inventory.application.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

import java.util.UUID;

public record CreateInventoryRequest(

        @NotNull
        UUID productId,

        @PositiveOrZero
        long initialStock

) {
}