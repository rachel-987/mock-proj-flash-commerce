package fstr.mock.flash_commerce.inventory.repository;

import fstr.mock.flash_commerce.inventory.model.Inventory;

import java.util.Optional;
import java.util.UUID;

public interface InventoryRepository {

    boolean existsByProductId(UUID productId);

    Optional<Inventory> findById(UUID id);

    Optional<Inventory> findByProductId(UUID productId);

    Optional<Inventory> findByProductIdForUpdate(UUID productId);

    Inventory save(Inventory inventory);
}