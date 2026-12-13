package fstr.mock.flash_commerce.catalog.service;

import fstr.mock.flash_commerce.catalog.cache.ProductCache;
import fstr.mock.flash_commerce.catalog.dto.ProductResponse;
import fstr.mock.flash_commerce.catalog.model.Product;

import fstr.mock.flash_commerce.shared.exception.BusinessException;
import fstr.mock.flash_commerce.shared.exception.ErrorCode;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.mockito.Mock;
import org.mockito.InjectMocks;
import org.mockito.InOrder;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ProductQueryServiceTest {

    @Mock
    private ProductService productService;

    @Mock
    private ProductCache productCache;

    @InjectMocks
    private ProductQueryService queryService;

    private UUID productId;

    private ProductResponse product;

    @BeforeEach
    void setUp() {

        productId = UUID.randomUUID();

        Instant now = Instant.parse("2026-12-20T04:00:00Z");

        product = new ProductResponse(
                productId,
                "SS-S24-256GB",
                "Samsung Galaxy S24",
                "Product cache test",
                new BigDecimal("18000000"),
                Product.Status.ACTIVE, now, now);
    }

    // ========================================
    // TC01 - CACHE HIT
    // ========================================

    @Test
    void shouldReturnCachedProductWithoutQueryingDatabase() {

        when(productCache.get(productId)).thenReturn(Optional.of(product));

        ProductResponse response = queryService.getById(productId);

        assertEquals(product, response);

        verify(productCache).get(productId);

        verifyNoInteractions(productService);

        verify(productCache, never()).put(any(ProductResponse.class));
    }

    // ========================================
    // TC02 - CACHE MISS
    // ========================================

    @Test
    void shouldLoadProductFromDatabaseWhenCacheMiss() {

        when(productCache.get(productId)).thenReturn(Optional.empty());

        when(productService.getById(productId)).thenReturn(product);

        ProductResponse response = queryService.getById(productId);

        assertEquals(product, response);

        verify(productService).getById(productId);

        verify(productCache).put(product);
    }

    // ========================================
    // TC03 - EXECUTION ORDER
    // ========================================

    @Test
    void shouldCheckCacheBeforeDatabaseAndPopulateCache() {

        when(productCache.get(productId)).thenReturn(Optional.empty());

        when(productService.getById(productId)).thenReturn(product);

        queryService.getById(productId);

        InOrder inOrder = inOrder(productCache, productService);

        inOrder.verify(productCache, times(2)).get(productId);

        inOrder.verify(productService).getById(productId);

        inOrder.verify(productCache).put(product);
    }

    // ========================================
    // TC04 - PRODUCT NOT FOUND
    // ========================================

    @Test
    void shouldNotPopulateCacheWhenProductNotFound() {

        when(productCache.get(productId)).thenReturn(Optional.empty());

        when(productService.getById(productId)).thenThrow(new BusinessException(ErrorCode.PRODUCT_NOT_FOUND));

        BusinessException ex = assertThrows(BusinessException.class, () -> queryService.getById(productId));

        assertEquals(ErrorCode.PRODUCT_NOT_FOUND, ex.getErrorCode());

        verify(productCache, never()).put(any(ProductResponse.class));
    }

    // ========================================
    // TC05 - MULTIPLE CACHE HITS
    // ========================================
    @Test
    void shouldNotQueryDatabaseForRepeatedCacheHits() {

        when(productCache.get(productId)).thenReturn(Optional.of(product));

        for (int i = 0; i < 100; i++) {
            ProductResponse response = queryService.getById(productId);
            assertEquals(product, response);
        }

        verify(productCache, times(100)).get(productId);

        verifyNoInteractions(productService);

        verify(productCache, never()).put(any(ProductResponse.class));
    }

    // ========================================
    // TC06 - DOUBLE CHECK CACHE
    // ========================================
    @Test
    void shouldSkipDatabaseWhenSecondCacheCheckHits() {

        when(productCache.get(productId)).thenReturn(Optional.empty(), Optional.of(product));

        ProductResponse response = queryService.getById(productId);

        assertEquals(product, response);

        verify(productCache, times(2)).get(productId);

        verifyNoInteractions(productService);

        verify(productCache, never()).put(any(ProductResponse.class));
    }

    // ========================================
    // TC07 - CLEANUP AFTER SUCCESS
    // ========================================
    @Test
    void shouldAllowNewLoadAfterPreviousLoadCompleted() {

        // Simulate cache being unavailable or evicted.
        when(productCache.get(productId)).thenReturn(Optional.empty());

        when(productService.getById(productId)).thenReturn(product);

        ProductResponse first = queryService.getById(productId);

        ProductResponse second = queryService.getById(productId);

        assertEquals(product, first);
        assertEquals(product, second);

        // Future must not remain in the registry.
        verify(productService, times(2)).getById(productId);

        verify(productCache, times(2)).put(product);
    }

    // ========================================
    // TC08 - CLEANUP AFTER FAILURE
    // ========================================
    @Test
    void shouldAllowRetryAfterLoaderFailure() {

        when(productCache.get(productId)).thenReturn(Optional.empty());

        when(productService.getById(productId)).thenThrow(new BusinessException(ErrorCode.PRODUCT_NOT_FOUND)).thenReturn(product);

        BusinessException ex = assertThrows(BusinessException.class, () -> queryService.getById(productId));

        assertEquals(ErrorCode.PRODUCT_NOT_FOUND, ex.getErrorCode());

        // The failed Future must have been removed.
        ProductResponse response = queryService.getById(productId);

        assertEquals(product, response);

        verify(productService, times(2)).getById(productId);

        verify(productCache).put(product);
    }

    // ========================================
    // TC09 - CONCURRENT SAME KEY
    // ========================================
    @Test
    void shouldLoadSameProductOnlyOnce() throws Exception {

        int requests = 100;
        int threads = 20;

        AtomicReference<ProductResponse> cached = new AtomicReference<>();

        when(productCache.get(productId)).thenAnswer(invocation -> Optional.ofNullable(cached.get()));

        when(productService.getById(productId)).thenReturn(product);

        doAnswer(invocation -> {
            ProductResponse value = invocation.getArgument(0);
            cached.set(value);
            return null;

        }).when(productCache).put(any(ProductResponse.class));

        ExecutorService executor = Executors.newFixedThreadPool(threads);

        CountDownLatch ready = new CountDownLatch(threads);

        CountDownLatch start = new CountDownLatch(1);

        List<Future<ProductResponse>> futures = new java.util.ArrayList<>();

        try {
            for (int i = 0; i < requests; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return queryService.getById(productId);
                }));
            }

            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();

            for (Future<ProductResponse> future : futures) {
                assertEquals(product, future.get(15, TimeUnit.SECONDS));
            }

            verify(productService, times(1)).getById(productId);
            verify(productCache, times(1)).put(product);

        } finally {
            start.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    // ========================================
    // TC10 - DIFFERENT KEYS CAN LOAD IN PARALLEL
    // ========================================
    @Test
    void shouldNotBlockDifferentProductIds() throws Exception {

        UUID secondProductId = UUID.randomUUID();

        ProductResponse secondProduct = new ProductResponse(
                secondProductId,
                "IPHONE-15",
                "iPhone 15",
                "Second product",
                new BigDecimal("20000000"),
                Product.Status.ACTIVE,
                product.createdAt(),
                product.updatedAt());

        CountDownLatch firstLoaderStarted = new CountDownLatch(1);

        CountDownLatch releaseFirstLoader = new CountDownLatch(1);

        when(productCache.get(any(UUID.class))).thenReturn(Optional.empty());
        when(productService.getById(productId)).thenAnswer(invocation -> {
            firstLoaderStarted.countDown();
            if (!releaseFirstLoader.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("First loader timed out");
            }
            return product;
        });
        when(productService.getById(secondProductId)).thenReturn(secondProduct);
        ExecutorService executor = Executors.newFixedThreadPool(2);

        try {
            Future<ProductResponse> first = executor.submit(() -> queryService.getById(productId));
            assertTrue(firstLoaderStarted.await(5, TimeUnit.SECONDS));

            // First Product is still loading.
            Future<ProductResponse> second = executor.submit(() -> queryService.getById(secondProductId));

            // Second Product must complete independently.
            assertEquals(secondProduct, second.get(5, TimeUnit.SECONDS));

            assertFalse(first.isDone());
            releaseFirstLoader.countDown();
            assertEquals(product, first.get(5, TimeUnit.SECONDS));
            verify(productService).getById(productId);
            verify(productService).getById(secondProductId);
        }
        finally {
            releaseFirstLoader.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }
    }
}