package fstr.mock.flash_commerce.flashsale.infrastructure.persistence;

import fstr.mock.flash_commerce.flashsale.domain.model.FlashSale;
import fstr.mock.flash_commerce.shared.domain.model.Money;
import fstr.mock.flash_commerce.shared.infrastructure.persistence.BaseJpaEntity;

import jakarta.persistence.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(
        name = "flash_sales",
        indexes = {
                @Index(
                        name = "idx_flash_sales_product",
                        columnList = "product_id"
                ),
                @Index(
                        name = "idx_flash_sales_status_time",
                        columnList = "status, start_at, end_at"
                ),
                @Index(
                        name = "idx_flash_sales_created_at",
                        columnList = "created_at DESC, id DESC"
                )
        }
)
public class FlashSaleJpaEntity extends BaseJpaEntity {

    @Column(name = "product_id", nullable = false, updatable = false)
    private UUID productId;

    @Column(nullable = false, length = 255)
    private String name;

    @Column(
            name = "original_price",
            nullable = false,
            precision = 19,
            scale = 0
    )
    private BigDecimal originalPrice;

    @Column(
            name = "sale_price",
            nullable = false,
            precision = 19,
            scale = 0
    )
    private BigDecimal salePrice;

    @Column(name = "total_quantity", nullable = false)
    private long totalQuantity;

    @Column(name = "reserved_quantity", nullable = false)
    private long reservedQuantity;

    @Column(name = "sold_quantity", nullable = false)
    private long soldQuantity;

    @Column(name = "max_per_customer", nullable = false)
    private long maxPerCustomer;

    @Column(name = "start_at", nullable = false)
    private Instant startAt;

    @Column(name = "end_at", nullable = false)
    private Instant endAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private FlashSale.Status status;

    protected FlashSaleJpaEntity() {
    }

    public static FlashSaleJpaEntity from(FlashSale flashSale) {

        FlashSaleJpaEntity entity = new FlashSaleJpaEntity();

        entity.id = flashSale.getId();
        entity.productId = flashSale.getProductId();
        entity.name = flashSale.getName();

        entity.originalPrice = flashSale.getOriginalPrice().amount();

        entity.salePrice = flashSale.getSalePrice().amount();

        entity.totalQuantity = flashSale.getTotalQuantity();
        entity.reservedQuantity = flashSale.getReservedQuantity();
        entity.soldQuantity = flashSale.getSoldQuantity();

        entity.maxPerCustomer = flashSale.getMaxPerCustomer();

        entity.startAt = flashSale.getStartAt();
        entity.endAt = flashSale.getEndAt();

        entity.status = flashSale.getStatus();

        entity.createdAt = flashSale.getCreatedAt();
        entity.updatedAt = flashSale.getUpdatedAt();

        return entity;
    }

    public FlashSale toDomain() {

        return FlashSale.restore(
                id,
                productId,
                name,

                Money.of(originalPrice),
                Money.of(salePrice),

                totalQuantity,
                reservedQuantity,
                soldQuantity,

                maxPerCustomer,

                startAt,
                endAt,

                status,

                createdAt,
                updatedAt
        );
    }
}