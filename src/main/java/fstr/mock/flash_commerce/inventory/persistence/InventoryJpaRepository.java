package fstr.mock.flash_commerce.inventory.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface InventoryJpaRepository
        extends JpaRepository<InventoryJpaEntity, UUID> {

    boolean existsByProductId(UUID productId);

    Optional<InventoryJpaEntity> findByProductId(
            UUID productId
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
        SELECT i
        FROM InventoryJpaEntity i
        WHERE i.productId = :productId
        """)
    Optional<InventoryJpaEntity> findByProductIdForUpdate(
            @Param("productId") UUID productId
    );
}