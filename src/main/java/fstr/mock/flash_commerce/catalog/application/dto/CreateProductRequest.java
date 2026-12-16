package fstr.mock.flash_commerce.catalog.application.dto;

import jakarta.validation.constraints.*;

import java.math.BigDecimal;

public record CreateProductRequest(

        @NotBlank
        @Size(min = 3, max = 50)
        String sku,

        @NotBlank
        @Size(max = 255)
        String name,

        @Size(max = 2000)
        String description,

        @NotNull
        @Positive
        @Digits(integer = 19, fraction = 0)
        BigDecimal price

) {
}