package fstr.mock.flash_commerce.catalog.service;

import fstr.mock.flash_commerce.catalog.cache.ProductCache;
import fstr.mock.flash_commerce.catalog.dto.ProductResponse;

import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class ProductQueryService {

    private final ProductService productService;

    private final ProductCache productCache;

    public ProductQueryService(
            ProductService productService,
            ProductCache productCache
    ) {

        this.productService = productService;
        this.productCache = productCache;
    }

    public ProductResponse getById(UUID id) {

        return productCache.get(id)
                .orElseGet(() -> {

                    ProductResponse product =
                            productService.getById(id);

                    productCache.put(product);

                    return product;
                });
    }
}