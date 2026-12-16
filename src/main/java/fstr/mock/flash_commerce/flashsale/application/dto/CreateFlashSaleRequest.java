package fstr.mock.flash_commerce.flashsale.application.dto;

import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record CreateFlashSaleRequest(

        @NotNull
        UUID productId,

        @NotBlank
        @Size(max = 255)
        String name,

        @NotNull
        @Positive
        BigDecimal salePrice,

        @Positive
        long totalQuantity,

        @Positive
        long maxPerCustomer,

        @NotNull
        Instant startAt,

        @NotNull
        Instant endAt

) {
}