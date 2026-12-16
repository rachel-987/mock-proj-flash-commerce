package fstr.mock.flash_commerce.catalog.application.port.out;

import fstr.mock.flash_commerce.catalog.application.dto.ProductResponse;

import java.util.UUID;

public interface ProductCache {

    ProductCacheResult get(UUID productId);

    void put(ProductResponse product);

    void putNotFound(UUID productId);

    void evict(UUID productId);
}