package fstr.mock.flash_commerce.catalog.application.port.out;

import fstr.mock.flash_commerce.catalog.application.dto.ProductResponse;

import java.util.Objects;

public record ProductCacheResult(
        Status status,
        ProductResponse product
) {

    public enum Status {
        HIT,
        MISS,
        NOT_FOUND
    }

    public ProductCacheResult {

        Objects.requireNonNull(status);

        if (status == Status.HIT && product == null) {

            throw new IllegalArgumentException(
                    "HIT requires a product"
            );
        }

        if (status != Status.HIT && product != null) {

            throw new IllegalArgumentException(
                    "Only HIT can contain a product"
            );
        }
    }

    public static ProductCacheResult hit(
            ProductResponse product
    ) {

        return new ProductCacheResult(
                Status.HIT,
                product
        );
    }

    public static ProductCacheResult miss() {

        return new ProductCacheResult(
                Status.MISS,
                null
        );
    }

    public static ProductCacheResult notFound() {

        return new ProductCacheResult(
                Status.NOT_FOUND,
                null
        );
    }

    public boolean isHit() {

        return status == Status.HIT;
    }

    public boolean isMiss() {

        return status == Status.MISS;
    }

    public boolean isNotFound() {

        return status == Status.NOT_FOUND;
    }
}