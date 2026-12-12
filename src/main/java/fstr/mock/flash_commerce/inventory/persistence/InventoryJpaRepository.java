package fstr.mock.flash_commerce.inventory.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface InventoryJpaRepository
        extends JpaRepository<InventoryJpaEntity, UUID> {

    boolean existsByProductId(UUID productId);

    Optional<InventoryJpaEntity> findByProductId(
            UUID productId
    );
}