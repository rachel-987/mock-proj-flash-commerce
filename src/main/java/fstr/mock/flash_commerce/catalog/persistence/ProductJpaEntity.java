package fstr.mock.flash_commerce.catalog.persistence;

import fstr.mock.flash_commerce.catalog.model.Money;
import fstr.mock.flash_commerce.catalog.model.Product;
import fstr.mock.flash_commerce.catalog.model.Sku;
import fstr.mock.flash_commerce.shared.persistence.BaseJpaEntity;
import jakarta.persistence.*;

import java.math.BigDecimal;

@Entity
@Table(name = "products")
public class ProductJpaEntity extends BaseJpaEntity {

    @Column(nullable = false, length = 50, updatable = false)
    private String sku;

    @Column(nullable = false, length = 255)
    private String name;

    @Column(nullable = false, length = 2000)
    private String description;

    @Column(nullable = false, precision = 19, scale = 0)
    private BigDecimal price;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Product.Status status;

    protected ProductJpaEntity() {
    }

    public static ProductJpaEntity from(Product product) {
        ProductJpaEntity entity = new ProductJpaEntity();

        entity.id = product.getId();
        entity.sku = product.getSku().value();
        entity.name = product.getName();
        entity.description = product.getDescription();
        entity.price = product.getPrice().amount();
        entity.status = product.getStatus();
        entity.createdAt = product.getCreatedAt();
        entity.updatedAt = product.getUpdatedAt();

        return entity;
    }

    public Product toDomain() {
        return Product.restore(
                id,
                Sku.of(sku),
                name,
                description,
                Money.of(price),
                status,
                createdAt,
                updatedAt
        );
    }
}