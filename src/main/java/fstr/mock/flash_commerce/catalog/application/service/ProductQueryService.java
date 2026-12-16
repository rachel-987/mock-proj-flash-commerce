package fstr.mock.flash_commerce.catalog.application.service;

import fstr.mock.flash_commerce.catalog.application.port.out.ProductCache;
import fstr.mock.flash_commerce.catalog.application.port.out.ProductCacheResult;
import fstr.mock.flash_commerce.catalog.application.port.out.ProductLoadLock;

import fstr.mock.flash_commerce.catalog.application.dto.ProductResponse;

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
    private static final long LOCK_WAIT_NANOS = TimeUnit.SECONDS.toNanos(2);
    private static final long LOCK_POLL_MILLIS = 50;

    private final ProductService productService;

    private final ProductCache productCache;
    private final ProductLoadLock productLoadLock;

    private final ConcurrentHashMap<UUID, CompletableFuture<ProductResponse>> inFlight = new ConcurrentHashMap<>();

    public ProductQueryService(ProductService productService, ProductCache productCache,
                               ProductLoadLock productLoadLock) {

        this.productService = productService;
        this.productCache = productCache;
        this.productLoadLock = productLoadLock;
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

                case MISS -> loadWithDistributedLock(id);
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

    private ProductResponse loadWithDistributedLock(UUID id) {
        String token = UUID.randomUUID().toString();
        long start = System.nanoTime();
        while (true) {
            ProductLoadLock.Result result = productLoadLock.tryAcquire(id, token);
            switch (result) {
                case ACQUIRED -> {
                    try {
                        // Another instance may have populated the cache before we acquired the lock.
                        ProductCacheResult cached = productCache.get(id);
                        return switch (cached.status()) {
                            case HIT -> cached.product();
                            case NOT_FOUND -> throw new BusinessException(ErrorCode.PRODUCT_NOT_FOUND);
                            case MISS -> loadFromDatabase(id);
                        };
                    } finally {
                        productLoadLock.release(id, token);
                    }
                }
                case UNAVAILABLE -> {
                    // Redis is optional; keep the existing local single-flight and fail-open behavior.
                    return loadFromDatabase(id);
                }
                case BUSY -> {
                    ProductCacheResult cached = productCache.get(id);
                    if (cached.isHit()) return cached.product();
                    if (cached.isNotFound()) throw new BusinessException(ErrorCode.PRODUCT_NOT_FOUND);
                    if (System.nanoTime() - start >= LOCK_WAIT_NANOS) {
                        // Bounded wait: read directly without overwriting the current loader's cache.
                        return productService.getById(id);
                    }
                    try {
                        Thread.sleep(LOCK_POLL_MILLIS);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("Interrupted while waiting for product load lock", ex);
                    }
                }
            }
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