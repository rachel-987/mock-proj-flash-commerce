package fstr.mock.flash_commerce.catalog.model;

import fstr.mock.flash_commerce.shared.exception.BusinessException;
import fstr.mock.flash_commerce.shared.exception.ErrorCode;
import fstr.mock.flash_commerce.shared.model.BaseEntity;
import fstr.mock.flash_commerce.shared.model.Money;

import java.time.Instant;
import java.util.UUID;

public class Product extends BaseEntity {

    public enum Status {
        ACTIVE,
        INACTIVE
    }

    private final Sku sku;

    private String name;
    private String description;
    private Money price;
    private Status status;

    private Product(
            UUID id,
            Sku sku,
            String name,
            String description,
            Money price,
            Status status,
            Instant createdAt,
            Instant updatedAt
    ) {
        super(id, createdAt, updatedAt);

        if (sku == null) {
            throw new BusinessException(
                    ErrorCode.INVALID_PRODUCT_SKU
            );
        }

        if (status == null) {
            throw new BusinessException(
                    ErrorCode.INVALID_PRODUCT_STATUS
            );
        }

        this.sku = sku;
        this.name = validateName(name);
        this.description = validateDescription(description);
        this.price = validatePrice(price);
        this.status = status;
    }

    public static Product create(
            Sku sku,
            String name,
            String description,
            Money price,
            Instant now
    ) {
        return new Product(
                UUID.randomUUID(),
                sku,
                name,
                description,
                price,
                Status.ACTIVE,
                now,
                now
        );
    }

    public static Product restore(
            UUID id,
            Sku sku,
            String name,
            String description,
            Money price,
            Status status,
            Instant createdAt,
            Instant updatedAt
    ) {
        return new Product(
                id,
                sku,
                name,
                description,
                price,
                status,
                createdAt,
                updatedAt
        );
    }

    public void update(
            String name,
            String description,
            Money price,
            Instant now
    ) {
        String validName = validateName(name);
        String validDescription = validateDescription(description);
        Money validPrice = validatePrice(price);

        if (this.name.equals(validName)
                && this.description.equals(validDescription)
                && this.price.equals(validPrice)) {
            return;
        }

        markUpdated(now);

        this.name = validName;
        this.description = validDescription;
        this.price = validPrice;
    }

    public void activate(Instant now) {
        if (status != Status.ACTIVE) {
            markUpdated(now);
            status = Status.ACTIVE;
        }
    }

    public void deactivate(Instant now) {
        if (status != Status.INACTIVE) {
            markUpdated(now);
            status = Status.INACTIVE;
        }
    }

    public boolean isActive() {
        return status == Status.ACTIVE;
    }

    private static String validateName(String name) {
        if (name == null
                || name.isBlank()
                || name.trim().length() > 255) {
            throw new BusinessException(
                    ErrorCode.INVALID_PRODUCT_NAME
            );
        }

        return name.trim();
    }

    private static String validateDescription(
            String description
    ) {
        String value = description == null
                ? ""
                : description.trim();

        if (value.length() > 2000) {
            throw new BusinessException(
                    ErrorCode.INVALID_PRODUCT_DESCRIPTION
            );
        }

        return value;
    }

    private static Money validatePrice(Money price) {
        if (price == null || !price.isPositive()) {
            throw new BusinessException(
                    ErrorCode.INVALID_PRODUCT_PRICE
            );
        }

        return price;
    }

    public Sku getSku() {
        return sku;
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    public Money getPrice() {
        return price;
    }

    public Status getStatus() {
        return status;
    }
}