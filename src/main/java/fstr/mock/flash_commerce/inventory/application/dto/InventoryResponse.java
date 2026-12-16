package fstr.mock.flash_commerce.inventory.application.dto;

import fstr.mock.flash_commerce.inventory.domain.model.Inventory;

import java.time.Instant;
import java.util.UUID;

public record InventoryResponse(

        UUID id,
        UUID productId,
        long totalStock,
        long reservedStock,
        long availableStock,
        Instant createdAt,
        Instant updatedAt

) {

    public static InventoryResponse from(Inventory inventory) {

        return new InventoryResponse(
                inventory.getId(),
                inventory.getProductId(),
                inventory.getTotalStock(),
                inventory.getReservedStock(),
                inventory.getAvailableStock(),
                inventory.getCreatedAt(),
                inventory.getUpdatedAt()
        );
    }
}