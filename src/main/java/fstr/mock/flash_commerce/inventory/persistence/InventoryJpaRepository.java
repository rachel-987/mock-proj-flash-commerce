package fstr.mock.flash_commerce.inventory.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.Modifying;
import java.time.Instant;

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

    /*
    Giá trị trả về là số lượng bản ghi bị ảnh hưởng (Affected Rows).
    Affected rows	Ý nghĩa
    1	Giữ hàng thành công
    0	Không đủ hàng, Product không có Inventory hoặc quantity không hợp lệ
    */
    @Modifying(
            flushAutomatically = true,
            clearAutomatically = true
    )
    @Query("""
        UPDATE InventoryJpaEntity i
        SET i.reservedStock = i.reservedStock + :quantity,
            i.updatedAt = :now,
            i.version = i.version + 1
        WHERE i.productId = :productId
          AND :quantity > 0
          AND i.totalStock - i.reservedStock >= :quantity
        """)

    int reserveStock(
            @Param("productId") UUID productId,
            @Param("quantity") long quantity,
            @Param("now") Instant now
    );
}