package fstr.mock.flash_commerce.inventory.infrastructure.persistence;

import fstr.mock.flash_commerce.inventory.domain.model.Inventory;
import fstr.mock.flash_commerce.shared.infrastructure.persistence.BaseJpaEntity;

import jakarta.persistence.*;

import java.util.UUID;

@Entity
@Table(
        name = "inventories",
        uniqueConstraints = {
                @UniqueConstraint(
                        name = "uk_inventories_product_id",
                        columnNames = "product_id"
                )
        }
)
public class InventoryJpaEntity extends BaseJpaEntity {

    @Column(
            name = "product_id",
            nullable = false,
            updatable = false
    )
    private UUID productId;

    @Column(
            name = "total_stock",
            nullable = false
    )
    private long totalStock;

    @Column(
            name = "reserved_stock",
            nullable = false
    )
    private long reservedStock;

    @Version
    @Column(
            name = "version",
            nullable = false
    )
    private Long version;

    protected InventoryJpaEntity() {
    }

    public static InventoryJpaEntity from(Inventory inventory) {

        InventoryJpaEntity entity = new InventoryJpaEntity();

        entity.id = inventory.getId();
        entity.productId = inventory.getProductId();
        entity.totalStock = inventory.getTotalStock();
        entity.reservedStock = inventory.getReservedStock();
        entity.createdAt = inventory.getCreatedAt();
        entity.updatedAt = inventory.getUpdatedAt();

        entity.version = inventory.getVersion();

        return entity;
    }

    public Inventory toDomain() {

        return Inventory.restore(
                id,
                productId,
                totalStock,
                reservedStock,
                createdAt,
                updatedAt,
                version
        );
    }
}