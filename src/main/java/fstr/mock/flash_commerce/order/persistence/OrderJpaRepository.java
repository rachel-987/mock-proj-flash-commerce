package fstr.mock.flash_commerce.order.persistence;

import fstr.mock.flash_commerce.order.model.Order;

import jakarta.persistence.LockModeType;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OrderJpaRepository
        extends JpaRepository<OrderJpaEntity, UUID> {

    Optional<OrderJpaEntity>
    findByCustomerIdAndIdempotencyKey(
            UUID customerId,
            String idempotencyKey
    );

    Page<OrderJpaEntity> findByCustomerId(
            UUID customerId,
            Pageable pageable
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT o
            FROM OrderJpaEntity o
            WHERE o.id = :id
            """)
    Optional<OrderJpaEntity> findByIdForUpdate(
            @Param("id") UUID id
    );

    @Query("""
            SELECT COALESCE(SUM(o.quantity), 0)
            FROM OrderJpaEntity o
            WHERE o.customerId = :customerId
              AND o.flashSaleId = :flashSaleId
              AND o.status IN :statuses
            """)
    long sumPurchasedQuantity(
            @Param("customerId") UUID customerId,
            @Param("flashSaleId") UUID flashSaleId,
            @Param("statuses")
            Collection<Order.Status> statuses
    );

    @Query("""
            SELECT o.id
            FROM OrderJpaEntity o
            WHERE o.status = :status
              AND o.expiresAt <= :now
            ORDER BY o.expiresAt ASC, o.id ASC
            """)
    List<UUID> findExpiredOrderIds(
            @Param("status") Order.Status status,
            @Param("now") Instant now,
            Pageable pageable
    );
}