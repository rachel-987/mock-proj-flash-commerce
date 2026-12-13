package fstr.mock.flash_commerce.catalog.service;

import fstr.mock.flash_commerce.catalog.cache.ProductCache;
import fstr.mock.flash_commerce.catalog.cache.ProductCacheResult;

import fstr.mock.flash_commerce.catalog.dto.ProductResponse;

import fstr.mock.flash_commerce.shared.exception.BusinessException;
import fstr.mock.flash_commerce.shared.exception.ErrorCode;

import org.springframework.stereotype.Service;

import java.util.UUID;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Service
public class ProductQueryService {

    private static final long WAIT_TIMEOUT_SECONDS = 10;

    private final ProductService productService;

    private final ProductCache productCache;

    private final ConcurrentHashMap<UUID, CompletableFuture<ProductResponse>> inFlight = new ConcurrentHashMap<>();

    public ProductQueryService(ProductService productService, ProductCache productCache) {

        this.productService = productService;
        this.productCache = productCache;
    }

    public ProductResponse getById(UUID id) {

        ProductCacheResult cached = productCache.get(id);

        // FAST PATH

        return switch (cached.status()) {

            case HIT -> cached.product();

            case NOT_FOUND -> throw new BusinessException(ErrorCode.PRODUCT_NOT_FOUND);

            case MISS -> loadWithSingleFlight(id);
        };
    }

    private ProductResponse loadWithSingleFlight(UUID id) {

        CompletableFuture<ProductResponse> newFuture = new CompletableFuture<>();

        CompletableFuture<ProductResponse> existingFuture = inFlight.putIfAbsent(id, newFuture);

        if (existingFuture != null) {

            return awaitResult(existingFuture);
        }

        try {

            // Double-check Cache.

            ProductCacheResult cached = productCache.get(id);

            ProductResponse product = switch (cached.status()) {

                case HIT -> cached.product();

                case NOT_FOUND -> throw new BusinessException(ErrorCode.PRODUCT_NOT_FOUND);

                case MISS -> loadFromDatabase(id);
            };

            newFuture.complete(product);

            return product;

        } catch (RuntimeException | Error ex) {

            newFuture.completeExceptionally(ex);

            throw ex;

        } finally {

            inFlight.remove(id, newFuture);
        }
    }

    private ProductResponse loadFromDatabase(UUID id) {

        ProductResponse product;

        try {

            product = productService.getById(id);

        } catch (BusinessException ex) {

            // Only cache actual PRODUCT_NOT_FOUND.

            if (ex.getErrorCode() == ErrorCode.PRODUCT_NOT_FOUND) {

                productCache.putNotFound(id);
            }

            throw ex;
        }

        productCache.put(product);

        return product;
    }

    private ProductResponse awaitResult(CompletableFuture<ProductResponse> future) {

        try {

            return future.get(WAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS);

        } catch (InterruptedException ex) {

            Thread.currentThread().interrupt();

            throw new IllegalStateException("Interrupted while waiting for product", ex);

        } catch (TimeoutException ex) {

            throw new IllegalStateException("Timed out while waiting for product", ex);

        } catch (ExecutionException ex) {

            Throwable cause = ex.getCause();

            if (cause instanceof RuntimeException runtimeException) {

                throw runtimeException;
            }

            if (cause instanceof Error error) {

                throw error;
            }

            throw new IllegalStateException("Failed to load product", cause);
        }
    }
}