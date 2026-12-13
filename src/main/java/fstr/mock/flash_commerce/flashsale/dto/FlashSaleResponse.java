package fstr.mock.flash_commerce.flashsale.dto;

import fstr.mock.flash_commerce.flashsale.model.FlashSale;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record FlashSaleResponse(

        UUID id,
        UUID productId,
        String name,

        BigDecimal originalPrice,
        BigDecimal salePrice,

        long totalQuantity,
        long reservedQuantity,
        long soldQuantity,
        long availableQuantity,

        long maxPerCustomer,

        Instant startAt,
        Instant endAt,

        FlashSale.Status status,
        boolean active,

        Instant createdAt,
        Instant updatedAt

) {

    public static FlashSaleResponse from(
            FlashSale flashSale,
            Instant now
    ) {
        return new FlashSaleResponse(
                flashSale.getId(),
                flashSale.getProductId(),
                flashSale.getName(),

                flashSale.getOriginalPrice().amount(),
                flashSale.getSalePrice().amount(),

                flashSale.getTotalQuantity(),
                flashSale.getReservedQuantity(),
                flashSale.getSoldQuantity(),
                flashSale.getAvailableQuantity(),

                flashSale.getMaxPerCustomer(),

                flashSale.getStartAt(),
                flashSale.getEndAt(),

                flashSale.getStatus(),
                flashSale.isActive(now),

                flashSale.getCreatedAt(),
                flashSale.getUpdatedAt()
        );
    }
}