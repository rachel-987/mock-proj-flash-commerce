package fstr.mock.flash_commerce.order.infrastructure.persistence;

import fstr.mock.flash_commerce.order.domain.model.Order;
import fstr.mock.flash_commerce.shared.domain.model.Money;
import fstr.mock.flash_commerce.shared.infrastructure.persistence.BaseJpaEntity;

import jakarta.persistence.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(
        name = "orders",

        uniqueConstraints = {
                @UniqueConstraint(
                        name = "uk_orders_customer_idempotency",
                        columnNames = {
                                "customer_id",
                                "idempotency_key"
                        }
                )
        },

        indexes = {
                @Index(
                        name = "idx_orders_customer_created",
                        columnList =
                                "customer_id, created_at DESC"
                ),

                @Index(
                        name = "idx_orders_customer_flash_sale_status",
                        columnList =
                                "customer_id, flash_sale_id, status"
                ),

                @Index(
                        name = "idx_orders_status_expires",
                        columnList =
                                "status, expires_at"
                ),

                @Index(
                        name = "idx_orders_created_at",
                        columnList =
                                "created_at DESC, id DESC"
                )
        }
)
public class OrderJpaEntity extends BaseJpaEntity {

    @Column(
            name = "customer_id",
            nullable = false,
            updatable = false
    )
    private UUID customerId;

    @Column(
            name = "flash_sale_id",
            nullable = false,
            updatable = false
    )
    private UUID flashSaleId;

    @Column(
            name = "product_id",
            nullable = false,
            updatable = false
    )
    private UUID productId;

    @Column(
            name = "idempotency_key",
            nullable = false,
            updatable = false,
            length = 100
    )
    private String idempotencyKey;

    @Column(
            nullable = false,
            updatable = false
    )
    private long quantity;

    @Column(
            name = "unit_price",
            nullable = false,
            updatable = false,
            precision = 19,
            scale = 0
    )
    private BigDecimal unitPrice;

    @Column(
            name = "total_amount",
            nullable = false,
            updatable = false,
            precision = 19,
            scale = 0
    )
    private BigDecimal totalAmount;

    @Enumerated(EnumType.STRING)
    @Column(
            nullable = false,
            length = 20
    )
    private Order.Status status;

    @Column(
            name = "expires_at",
            nullable = false,
            updatable = false
    )
    private Instant expiresAt;

    @Column(name = "paid_at")
    private Instant paidAt;

    protected OrderJpaEntity() {
    }

    public static OrderJpaEntity from(Order order) {

        OrderJpaEntity entity = new OrderJpaEntity();

        entity.id = order.getId();

        entity.customerId = order.getCustomerId();
        entity.flashSaleId = order.getFlashSaleId();
        entity.productId = order.getProductId();

        entity.idempotencyKey = order.getIdempotencyKey();

        entity.quantity = order.getQuantity();

        entity.unitPrice = order.getUnitPrice().amount();

        entity.totalAmount = order.getTotalAmount().amount();

        entity.status = order.getStatus();

        entity.expiresAt = order.getExpiresAt();
        entity.paidAt = order.getPaidAt();

        entity.createdAt = order.getCreatedAt();
        entity.updatedAt = order.getUpdatedAt();

        return entity;
    }

    public Order toDomain() {

        return Order.restore(
                id,

                customerId,
                flashSaleId,
                productId,

                idempotencyKey,

                quantity,

                Money.of(unitPrice),

                status,

                expiresAt,
                paidAt,

                createdAt,
                updatedAt
        );
    }
}