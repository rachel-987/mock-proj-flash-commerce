package fstr.mock.flash_commerce.inventory.dto;

import jakarta.validation.constraints.Positive;

public record StockRequest(

        @Positive
        long quantity

) {
}