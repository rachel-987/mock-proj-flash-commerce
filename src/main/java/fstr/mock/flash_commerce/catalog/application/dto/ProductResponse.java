package fstr.mock.flash_commerce.catalog.application.dto;

import fstr.mock.flash_commerce.catalog.domain.model.Product;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record ProductResponse(
        UUID id,
        String sku,
        String name,
        String description,
        BigDecimal price,
        Product.Status status,
        Instant createdAt,
        Instant updatedAt

) {

    public static ProductResponse from(Product product) {
        return new ProductResponse(
                product.getId(),
                product.getSku().value(),
                product.getName(),
                product.getDescription(),
                product.getPrice().amount(),
                product.getStatus(),
                product.getCreatedAt(),
                product.getUpdatedAt()
        );
    }
}