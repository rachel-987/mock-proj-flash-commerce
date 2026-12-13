package fstr.mock.flash_commerce.catalog.service;

import fstr.mock.flash_commerce.catalog.cache.ProductCache;
import fstr.mock.flash_commerce.catalog.dto.ProductResponse;

import org.springframework.stereotype.Service;

import java.util.Optional;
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

    private final ConcurrentHashMap<
            UUID,
            CompletableFuture<ProductResponse>
            > inFlight = new ConcurrentHashMap<>();

    public ProductQueryService(
            ProductService productService,
            ProductCache productCache
    ) {

        this.productService = productService;
        this.productCache = productCache;
    }

    public ProductResponse getById(UUID id) {

        // STEP 1: Fast path - Cache Hit.

        Optional<ProductResponse> cached =
                productCache.get(id);

        if (cached.isPresent()) {

            return cached.get();
        }

        // STEP 2: Create a candidate Future.

        CompletableFuture<ProductResponse> newFuture =
                new CompletableFuture<>();

        // STEP 3: Elect a loader atomically.

        CompletableFuture<ProductResponse> existingFuture =
                inFlight.putIfAbsent(
                        id,
                        newFuture
                );

        // STEP 4: Another thread is already loading.

        if (existingFuture != null) {

            return awaitResult(existingFuture);
        }

        // STEP 5: Current thread becomes loader.

        try {

            // Double-check cache after becoming loader.

            ProductResponse product = productCache
                    .get(id)
                    .orElseGet(() -> {

                        ProductResponse loaded =
                                productService.getById(id);

                        productCache.put(loaded);

                        return loaded;
                    });

            // Notify all waiting threads.

            newFuture.complete(product);

            return product;

        } catch (RuntimeException | Error ex) {

            // Propagate the failure to all waiters.

            newFuture.completeExceptionally(ex);

            throw ex;

        } finally {

            // Always clean up in-flight registry.

            inFlight.remove(id, newFuture);
        }
    }

    private ProductResponse awaitResult(
            CompletableFuture<ProductResponse> future
    ) {

        try {

            return future.get(
                    WAIT_TIMEOUT_SECONDS,
                    TimeUnit.SECONDS
            );

        } catch (InterruptedException ex) {

            Thread.currentThread().interrupt();

            throw new IllegalStateException(
                    "Interrupted while waiting for product",
                    ex
            );

        } catch (TimeoutException ex) {

            throw new IllegalStateException(
                    "Timed out while waiting for product",
                    ex
            );

        } catch (ExecutionException ex) {

            Throwable cause = ex.getCause();

            if (cause instanceof RuntimeException runtimeException) {

                throw runtimeException;
            }

            if (cause instanceof Error error) {

                throw error;
            }

            throw new IllegalStateException(
                    "Failed to load product",
                    cause
            );
        }
    }
}