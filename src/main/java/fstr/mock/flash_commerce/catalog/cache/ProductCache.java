package fstr.mock.flash_commerce.catalog.cache;

import fstr.mock.flash_commerce.catalog.dto.ProductResponse;

import java.util.Optional;
import java.util.UUID;

public interface ProductCache {

    Optional<ProductResponse> get(UUID productId);

    void put(ProductResponse product);

    void evict(UUID productId);
}