package fstr.mock.flash_commerce.flashsale.persistence;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface FlashSaleJpaRepository
        extends JpaRepository<FlashSaleJpaEntity, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT f
            FROM FlashSaleJpaEntity f
            WHERE f.id = :id
            """)
    Optional<FlashSaleJpaEntity> findByIdForUpdate(
            @Param("id") UUID id
    );
}