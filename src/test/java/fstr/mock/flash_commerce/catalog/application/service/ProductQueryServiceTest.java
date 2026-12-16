
package fstr.mock.flash_commerce.catalog.application.service;

import fstr.mock.flash_commerce.catalog.application.port.out.ProductCache;
import fstr.mock.flash_commerce.catalog.application.port.out.ProductCacheResult;
import fstr.mock.flash_commerce.catalog.application.port.out.ProductLoadLock;
import fstr.mock.flash_commerce.catalog.application.dto.ProductResponse;
import fstr.mock.flash_commerce.catalog.domain.model.Product;
import fstr.mock.flash_commerce.shared.exception.BusinessException;
import fstr.mock.flash_commerce.shared.exception.ErrorCode;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.mockito.InjectMocks;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for ProductQueryService.
 *
 * Covered features:
 *
 * 1. Cache Aside Pattern.
 * 2. Double-check Cache.
 * 3. Single Flight Pattern.
 * 4. Concurrent product loading.
 * 5. In-flight registry cleanup.
 * 6. Negative Caching.
 * 7. Exception handling.
 *
 * These tests use Mockito to simulate ProductService
 * and ProductCache.
 *
 * No real PostgreSQL or Redis connection is required.
 */
@ExtendWith(MockitoExtension.class)
class ProductQueryServiceTest {

    // Mock database-facing service.
    @Mock
    private ProductService productService;

    // Mock cache output port.
    @Mock
    private ProductCache productCache;

    @Mock
    private ProductLoadLock productLoadLock;

    // Automatically inject mocked dependencies.
    @InjectMocks
    private ProductQueryService queryService;

    private UUID productId;

    private ProductResponse product;

    // ================================================
    // TEST SETUP
    // ================================================

    @BeforeEach
    void setUp() {

        // Preserve original cache-aside tests on the fail-open path.
        lenient().when(productLoadLock.tryAcquire(any(UUID.class), anyString()))
                .thenReturn(ProductLoadLock.Result.UNAVAILABLE);
        productId = UUID.randomUUID();

        Instant now = Instant.parse(
                "2026-12-20T04:00:00Z"
        );

        // Create a sample product used by each test.
        product = new ProductResponse(
                productId,
                "SS-S24-256GB",
                "Samsung Galaxy S24",
                "Product cache unit test",
                new BigDecimal("18000000"),
                Product.Status.ACTIVE,
                now,
                now
        );
    }

    // ================================================
    // GROUP 1: CACHE ASIDE PATTERN
    // ================================================

    /**
     * TC01 - Positive Cache Hit.
     *
     * When the product already exists in the cache,
     * return the cached data without accessing
     * ProductService or populating the cache again.
     */
    @Test
    void shouldReturnCachedProductWithoutQueryingDatabase() {

        // Arrange
        when(productCache.get(productId))
                .thenReturn(
                        ProductCacheResult.hit(product)
                );

        // Act
        ProductResponse response =
                queryService.getById(productId);

        // Assert
        assertEquals(product, response);

        verify(productCache, times(1))
                .get(productId);

        // Database must not be accessed.
        verifyNoInteractions(productService);

        // Existing cache must not be populated again.
        verify(productCache, never())
                .put(any(ProductResponse.class));

        verify(productCache, never())
                .putNotFound(any(UUID.class));
    }

    /**
     * TC02 - Cache Miss.
     *
     * When both cache checks return MISS,
     * load the product from the database
     * and populate the positive cache.
     */
    @Test
    void shouldLoadProductFromDatabaseWhenCacheMiss() {

        // Arrange
        when(productCache.get(productId))
                .thenReturn(
                        ProductCacheResult.miss()
                );

        when(productService.getById(productId))
                .thenReturn(product);

        // Act
        ProductResponse response =
                queryService.getById(productId);

        // Assert
        assertEquals(product, response);

        // Initial lookup + double-check lookup.
        verify(productCache, times(2))
                .get(productId);

        // Load from database exactly once.
        verify(productService, times(1))
                .getById(productId);

        // Populate positive cache.
        verify(productCache, times(1))
                .put(product);

        verify(productCache, never())
                .putNotFound(any(UUID.class));
    }

    /**
     * TC03 - Cache Aside Execution Order.
     *
     * Verify the correct execution sequence:
     *
     * 1. Initial cache lookup.
     * 2. Double-check cache after becoming loader.
     * 3. Load from database.
     * 4. Populate cache.
     */
    @Test
    void shouldCheckCacheBeforeDatabaseAndPopulateCache() {

        // Arrange
        when(productCache.get(productId))
                .thenReturn(
                        ProductCacheResult.miss()
                );

        when(productService.getById(productId))
                .thenReturn(product);

        // Act
        ProductResponse response =
                queryService.getById(productId);

        // Assert
        assertEquals(product, response);

        // Verify method invocation order.
        InOrder inOrder = inOrder(
                productCache,
                productService
        );

        inOrder.verify(productCache, times(2))
                .get(productId);

        inOrder.verify(productService)
                .getById(productId);

        inOrder.verify(productCache)
                .put(product);

        inOrder.verifyNoMoreInteractions();
    }

    /**
     * TC04 - Product Not Found.
     *
     * When the database confirms that the product
     * does not exist:
     *
     * - Preserve PRODUCT_NOT_FOUND error.
     * - Do not populate positive cache.
     * - Populate negative cache.
     */
    @Test
    void shouldPopulateNegativeCacheWhenDatabaseReturnsNotFound() {

        // Arrange
        when(productCache.get(productId))
                .thenReturn(
                        ProductCacheResult.miss()
                );

        when(productService.getById(productId))
                .thenThrow(
                        new BusinessException(
                                ErrorCode.PRODUCT_NOT_FOUND
                        )
                );

        // Act
        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> queryService.getById(productId)
        );

        // Assert
        assertEquals(
                ErrorCode.PRODUCT_NOT_FOUND,
                ex.getErrorCode()
        );

        verify(productService, times(1))
                .getById(productId);

        // Missing product must not be positively cached.
        verify(productCache, never())
                .put(any(ProductResponse.class));

        // Store negative cache marker.
        verify(productCache, times(1))
                .putNotFound(productId);
    }

    /**
     * TC05 - Repeated Cache Hits.
     *
     * Simulate 100 sequential requests for an
     * already cached product.
     *
     * Expected:
     * - 100 cache lookups.
     * - 0 database loads.
     * - 0 cache writes.
     */
    @Test
    void shouldNotQueryDatabaseForRepeatedCacheHits() {

        // Arrange
        int requests = 100;

        when(productCache.get(productId))
                .thenReturn(
                        ProductCacheResult.hit(product)
                );

        // Act
        for (int i = 0; i < requests; i++) {

            ProductResponse response =
                    queryService.getById(productId);

            assertEquals(product, response);
        }

        // Assert
        verify(productCache, times(requests))
                .get(productId);

        verifyNoInteractions(productService);

        verify(productCache, never())
                .put(any(ProductResponse.class));

        verify(productCache, never())
                .putNotFound(any(UUID.class));
    }

    // ================================================
    // GROUP 2: SINGLE FLIGHT PATTERN
    // ================================================

    /**
     * TC06 - Double-check Cache.
     *
     * Simulate the following race condition:
     *
     * 1. Current thread receives Cache MISS.
     * 2. Another thread populates the cache.
     * 3. Current thread becomes loader.
     * 4. Second cache lookup returns HIT.
     *
     * Expected:
     * No unnecessary database query.
     */
    @Test
    void shouldSkipDatabaseWhenSecondCacheCheckHits() {

        // Arrange
        when(productCache.get(productId))
                .thenReturn(
                        ProductCacheResult.miss(),
                        ProductCacheResult.hit(product)
                );

        // Act
        ProductResponse response =
                queryService.getById(productId);

        // Assert
        assertEquals(product, response);

        verify(productCache, times(2))
                .get(productId);

        // Another loader already populated the cache.
        verifyNoInteractions(productService);

        verify(productCache, never())
                .put(any(ProductResponse.class));

        verify(productCache, never())
                .putNotFound(any(UUID.class));
    }

    /**
     * TC07 - In-flight Cleanup After Success.
     *
     * Simulate a cache that always returns MISS,
     * for example when Redis is unavailable.
     *
     * After the first load completes, its Future
     * must be removed from the in-flight registry.
     *
     * The second request must be able to start
     * a new database load.
     */
    @Test
    void shouldAllowNewLoadAfterPreviousLoadCompleted() {

        // Arrange
        when(productCache.get(productId))
                .thenReturn(
                        ProductCacheResult.miss()
                );

        when(productService.getById(productId))
                .thenReturn(product);

        // Act
        ProductResponse first =
                queryService.getById(productId);

        ProductResponse second =
                queryService.getById(productId);

        // Assert
        assertEquals(product, first);

        assertEquals(product, second);

        // Two independent loads should occur because
        // the cache always returns MISS.
        verify(productService, times(2))
                .getById(productId);

        verify(productCache, times(2))
                .put(product);

        // Each load performs two cache checks.
        verify(productCache, times(4))
                .get(productId);
    }

    /**
     * TC08 - In-flight Cleanup After Failure.
     *
     * The first database load fails with PRODUCT_NOT_FOUND.
     *
     * The failed CompletableFuture must be completed
     * exceptionally and removed from the registry.
     *
     * A subsequent request must be able to retry
     * after the cache becomes unavailable or expires.
     */
    @Test
    void shouldAllowRetryAfterLoaderFailure() {

        // Arrange
        // Always return MISS to simulate an unavailable
        // or expired cache, including negative cache.
        when(productCache.get(productId))
                .thenReturn(
                        ProductCacheResult.miss()
                );

        when(productService.getById(productId))
                .thenThrow(
                        new BusinessException(
                                ErrorCode.PRODUCT_NOT_FOUND
                        )
                )
                .thenReturn(product);

        // Act - First request fails.
        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> queryService.getById(productId)
        );

        // Assert first request.
        assertEquals(
                ErrorCode.PRODUCT_NOT_FOUND,
                ex.getErrorCode()
        );

        // Act - Second request retries successfully.
        ProductResponse response =
                queryService.getById(productId);

        // Assert second request.
        assertEquals(product, response);

        // Failed Future must not remain in the registry.
        verify(productService, times(2))
                .getById(productId);

        // First request attempts negative cache population.
        verify(productCache, times(1))
                .putNotFound(productId);

        // Second request populates positive cache.
        verify(productCache, times(1))
                .put(product);
    }

    /**
     * TC09 - Concurrent Requests For The Same Key.
     *
     * Simulate 100 requests using 20 worker threads.
     *
     * All requests access the same product ID.
     *
     * Expected:
     * - All requests return the correct product.
     * - Database is loaded exactly once.
     * - Cache is populated exactly once.
     *
     * AtomicReference simulates a thread-safe cache.
     */
    @Test
    void shouldLoadSameProductOnlyOnce()
            throws Exception {

        // Arrange
        int requests = 100;

        int threads = 20;

        AtomicReference<ProductResponse> cached =
                new AtomicReference<>();

        // Simulate dynamic cache state.
        when(productCache.get(productId))
                .thenAnswer(invocation -> {

                    ProductResponse value =
                            cached.get();

                    return value == null
                            ? ProductCacheResult.miss()
                            : ProductCacheResult.hit(value);
                });

        when(productService.getById(productId))
                .thenReturn(product);

        // Simulate writing a product into the cache.
        doAnswer(invocation -> {

            ProductResponse value =
                    invocation.getArgument(0);

            cached.set(value);

            return null;

        }).when(productCache).put(
                any(ProductResponse.class)
        );

        ExecutorService executor =
                Executors.newFixedThreadPool(threads);

        // Wait until all initial workers are ready.
        CountDownLatch ready =
                new CountDownLatch(threads);

        // Release workers at approximately the same time.
        CountDownLatch start =
                new CountDownLatch(1);

        List<Future<ProductResponse>> futures =
                new ArrayList<>();

        try {

            // Act
            for (int i = 0; i < requests; i++) {

                futures.add(
                        executor.submit(() -> {

                            ready.countDown();

                            start.await();

                            return queryService.getById(
                                    productId
                            );
                        })
                );
            }

            assertTrue(
                    ready.await(
                            5,
                            TimeUnit.SECONDS
                    ),
                    "Worker threads did not become ready"
            );

            // Start concurrent requests.
            start.countDown();

            // Assert all responses.
            for (Future<ProductResponse> future : futures) {

                ProductResponse response =
                        future.get(
                                15,
                                TimeUnit.SECONDS
                        );

                assertEquals(product, response);
            }

            // Single Flight must prevent duplicate loads.
            verify(productService, times(1))
                    .getById(productId);

            verify(productCache, times(1))
                    .put(product);

            assertEquals(product, cached.get());

            verify(productCache, never())
                    .putNotFound(any(UUID.class));

            System.out.println("""
                    
                    ========================================
                        SINGLE FLIGHT UNIT TEST
                    ========================================
                    Requests            : %d
                    Threads             : %d
                    Verified DB loads   : 1
                    Verified cache puts : 1
                    ========================================
                    """.formatted(
                    requests,
                    threads
            ));

        } finally {

            // Prevent blocked workers if a test fails.
            start.countDown();

            executor.shutdownNow();

            assertTrue(
                    executor.awaitTermination(
                            10,
                            TimeUnit.SECONDS
                    ),
                    "Executor did not terminate"
            );
        }
    }

    /**
     * TC10 - Independent Loading For Different Keys.
     *
     * Single Flight must synchronize by product ID,
     * not lock the entire ProductQueryService.
     *
     * Keep the first product loader blocked,
     * then request a different product.
     *
     * The second request must complete independently.
     */
    @Test
    void shouldNotBlockDifferentProductIds()
            throws Exception {

        // Arrange
        UUID secondProductId = UUID.randomUUID();

        ProductResponse secondProduct =
                new ProductResponse(
                        secondProductId,
                        "IPHONE-15",
                        "iPhone 15",
                        "Second product",
                        new BigDecimal("20000000"),
                        Product.Status.ACTIVE,
                        product.createdAt(),
                        product.updatedAt()
                );

        CountDownLatch firstLoaderStarted =
                new CountDownLatch(1);

        CountDownLatch releaseFirstLoader =
                new CountDownLatch(1);

        // Both products start with Cache MISS.
        when(productCache.get(any(UUID.class)))
                .thenReturn(
                        ProductCacheResult.miss()
                );

        // Block the first database load intentionally.
        when(productService.getById(productId))
                .thenAnswer(invocation -> {

                    firstLoaderStarted.countDown();

                    boolean released =
                            releaseFirstLoader.await(
                                    10,
                                    TimeUnit.SECONDS
                            );

                    if (!released) {

                        throw new IllegalStateException(
                                "First loader timed out"
                        );
                    }

                    return product;
                });

        // The second database load returns normally.
        when(productService.getById(secondProductId))
                .thenReturn(secondProduct);

        ExecutorService executor =
                Executors.newFixedThreadPool(2);

        try {

            // Act - Start loading the first product.
            Future<ProductResponse> first =
                    executor.submit(() ->
                            queryService.getById(productId)
                    );

            assertTrue(
                    firstLoaderStarted.await(
                            5,
                            TimeUnit.SECONDS
                    ),
                    "First loader did not start"
            );

            // First loader is currently blocked.
            assertFalse(first.isDone());

            // Start loading a different product.
            Future<ProductResponse> second =
                    executor.submit(() ->
                            queryService.getById(
                                    secondProductId
                            )
                    );

            // Assert that the second product completes
            // while the first product is still loading.
            assertEquals(
                    secondProduct,
                    second.get(
                            5,
                            TimeUnit.SECONDS
                    )
            );

            assertFalse(
                    first.isDone(),
                    "First loader should still be blocked"
            );

            // Release the first loader.
            releaseFirstLoader.countDown();

            assertEquals(
                    product,
                    first.get(
                            5,
                            TimeUnit.SECONDS
                    )
            );

            verify(productService, times(1))
                    .getById(productId);

            verify(productService, times(1))
                    .getById(secondProductId);

            verify(productCache, times(1))
                    .put(product);

            verify(productCache, times(1))
                    .put(secondProduct);

            System.out.println(
                    "DIFFERENT PRODUCT IDS LOADED INDEPENDENTLY"
            );

        } finally {

            // Always release the blocked loader.
            releaseFirstLoader.countDown();

            executor.shutdownNow();

            assertTrue(
                    executor.awaitTermination(
                            10,
                            TimeUnit.SECONDS
                    ),
                    "Executor did not terminate"
            );
        }
    }

    // ================================================
    // GROUP 3: NEGATIVE CACHING
    // ================================================

    /**
     * TC11 - Negative Cache Hit.
     *
     * When the cache already contains NOT_FOUND:
     *
     * - Return PRODUCT_NOT_FOUND immediately.
     * - Do not query the database.
     * - Do not refresh negative cache TTL.
     */
    @Test
    void shouldThrowNotFoundWithoutQueryingDatabase() {

        // Arrange
        when(productCache.get(productId))
                .thenReturn(
                        ProductCacheResult.notFound()
                );

        // Act
        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> queryService.getById(productId)
        );

        // Assert
        assertEquals(
                ErrorCode.PRODUCT_NOT_FOUND,
                ex.getErrorCode()
        );

        verify(productCache, times(1))
                .get(productId);

        // Negative cache hit bypasses database.
        verifyNoInteractions(productService);

        verify(productCache, never())
                .put(any(ProductResponse.class));

        // Do not extend the negative cache TTL.
        verify(productCache, never())
                .putNotFound(any(UUID.class));
    }

    /**
     * TC12 - Double-check Negative Cache.
     *
     * Simulate another loader populating negative cache
     * between the initial lookup and the second lookup.
     *
     * Expected:
     * Return PRODUCT_NOT_FOUND without database access.
     */
    @Test
    void shouldSkipDatabaseWhenSecondCheckFindsNegativeCache() {

        // Arrange
        when(productCache.get(productId))
                .thenReturn(
                        ProductCacheResult.miss(),
                        ProductCacheResult.notFound()
                );

        // Act
        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> queryService.getById(productId)
        );

        // Assert
        assertEquals(
                ErrorCode.PRODUCT_NOT_FOUND,
                ex.getErrorCode()
        );

        verify(productCache, times(2))
                .get(productId);

        verifyNoInteractions(productService);

        verify(productCache, never())
                .put(any(ProductResponse.class));

        verify(productCache, never())
                .putNotFound(any(UUID.class));
    }

    /**
     * TC13 - Repeated Requests For A Missing Product.
     *
     * Simulate 1000 sequential requests for the same
     * product ID that does not exist in the database.
     *
     * Expected:
     * - First request loads the database.
     * - First request populates negative cache.
     * - Remaining 999 requests hit negative cache.
     * - All requests receive PRODUCT_NOT_FOUND.
     * - Database is loaded only once.
     */
    @Test
    void shouldPreventRepeatedDatabaseQueriesForMissingProduct() {

        // Arrange
        int requests = 1000;

        AtomicReference<ProductCacheResult> cacheState =
                new AtomicReference<>(
                        ProductCacheResult.miss()
                );

        // Simulate dynamic cache state.
        when(productCache.get(productId))
                .thenAnswer(invocation ->
                        cacheState.get()
                );

        when(productService.getById(productId))
                .thenThrow(
                        new BusinessException(
                                ErrorCode.PRODUCT_NOT_FOUND
                        )
                );

        // Simulate writing the negative cache marker.
        doAnswer(invocation -> {

            cacheState.set(
                    ProductCacheResult.notFound()
            );

            return null;

        }).when(productCache).putNotFound(productId);

        // Act
        for (int i = 0; i < requests; i++) {

            BusinessException ex = assertThrows(
                    BusinessException.class,
                    () -> queryService.getById(productId)
            );

            assertEquals(
                    ErrorCode.PRODUCT_NOT_FOUND,
                    ex.getErrorCode()
            );
        }

        // Assert
        // Only the first request accesses database.
        verify(productService, times(1))
                .getById(productId);

        // Negative cache is populated exactly once.
        verify(productCache, times(1))
                .putNotFound(productId);

        // No positive cache entry is created.
        verify(productCache, never())
                .put(any(ProductResponse.class));

        // First request performs two cache lookups.
        // Remaining requests perform one lookup each.
        verify(productCache, times(requests + 1))
                .get(productId);

        assertTrue(
                cacheState.get().isNotFound()
        );

        System.out.println("""
                
                ========================================
                    NEGATIVE CACHING UNIT TEST
                ========================================
                Total requests      : %d
                Not found responses : %d
                Verified DB loads   : 1
                Negative cache hits : %d
                DB loads avoided    : %d
                DB load reduction   : %.2f%%
                ========================================
                """.formatted(
                requests,
                requests,
                requests - 1,
                requests - 1,
                (requests - 1) * 100.0 / requests
        ));
    }

    /**
     * TC14 - Do Not Cache Infrastructure Failure.
     *
     * Database failure does not mean that a product
     * does not exist.
     *
     * Negative cache must only be populated when
     * the database-facing service explicitly throws
     * PRODUCT_NOT_FOUND.
     */
    @Test
    void shouldNotPopulateNegativeCacheWhenDatabaseFails() {

        // Arrange
        when(productCache.get(productId))
                .thenReturn(
                        ProductCacheResult.miss()
                );

        IllegalStateException databaseException =
                new IllegalStateException(
                        "Database unavailable"
                );

        when(productService.getById(productId))
                .thenThrow(databaseException);

        // Act
        IllegalStateException ex = assertThrows(
                IllegalStateException.class,
                () -> queryService.getById(productId)
        );

        // Assert
        assertSame(databaseException, ex);

        verify(productService, times(1))
                .getById(productId);

        // Never convert infrastructure errors
        // into negative cache entries.
        verify(productCache, never())
                .putNotFound(any(UUID.class));

        verify(productCache, never())
                .put(any(ProductResponse.class));
    }
    @Test
    void shouldReleaseDistributedLockWhenDatabaseFails() {
        when(productCache.get(productId)).thenReturn(ProductCacheResult.miss());
        when(productLoadLock.tryAcquire(eq(productId), anyString()))
                .thenReturn(ProductLoadLock.Result.ACQUIRED);
        IllegalStateException failure = new IllegalStateException("Database unavailable");
        when(productService.getById(productId)).thenThrow(failure);

        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> queryService.getById(productId)));

        var token = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(productLoadLock).tryAcquire(eq(productId), token.capture());
        verify(productLoadLock).release(productId, token.getValue());
        verify(productCache, never()).putNotFound(productId);
    }

    @Test
    void shouldReturnCacheFilledByAnotherLockOwner() {
        when(productCache.get(productId)).thenReturn(
                ProductCacheResult.miss(), ProductCacheResult.miss(), ProductCacheResult.hit(product));
        when(productLoadLock.tryAcquire(eq(productId), anyString()))
                .thenReturn(ProductLoadLock.Result.BUSY);

        assertEquals(product, queryService.getById(productId));
        verifyNoInteractions(productService);
        verify(productLoadLock, never()).release(any(UUID.class), anyString());
    }

    @Test
    void shouldReadWithoutPopulatingCacheWhenLockWaitExpires() {
        when(productCache.get(productId)).thenReturn(ProductCacheResult.miss());
        when(productLoadLock.tryAcquire(eq(productId), anyString()))
                .thenReturn(ProductLoadLock.Result.BUSY);
        when(productService.getById(productId)).thenReturn(product);

        assertEquals(product, queryService.getById(productId));
        verify(productService, times(1)).getById(productId);
        verify(productCache, never()).put(any(ProductResponse.class));
        verify(productCache, never()).putNotFound(any(UUID.class));
        verify(productLoadLock, never()).release(any(UUID.class), anyString());
    }

}
