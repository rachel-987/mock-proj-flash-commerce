package fstr.mock.flash_commerce.inventory.application.dto;

import jakarta.validation.constraints.Positive;

public record StockRequest(

        @Positive
        long quantity

) {
}