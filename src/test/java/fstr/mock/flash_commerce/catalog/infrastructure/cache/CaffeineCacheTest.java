
package fstr.mock.flash_commerce.catalog.infrastructure.cache;

import fstr.mock.flash_commerce.catalog.application.port.out.ProductCacheResult;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import com.github.benmanes.caffeine.cache.stats.CacheStats;

import fstr.mock.flash_commerce.catalog.application.dto.ProductResponse;
import fstr.mock.flash_commerce.catalog.domain.model.Product;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Standalone Caffeine cache experiments.
 *
 * Covered features:
 *
 * 1. Basic cache operations.
 * 2. Cache expiration.
 * 3. Maximum size and automatic eviction.
 * 4. Cache statistics.
 * 5. Atomic cache loading.
 * 6. Negative caching.
 * 7. Cache instance isolation.
 * 8. Local cache performance.
 *
 * No Spring ApplicationContext, PostgreSQL,
 * Redis or Mockito is required.
 */
class CaffeineCacheTest {

    private UUID productId;

    private ProductResponse product;

    private Cache<UUID, ProductResponse> cache;

    private MutableTicker ticker;   // kiểm soát thời gian

    // ================================================
    // TEST SETUP
    // ================================================

    @BeforeEach
    void setUp() {

        productId = UUID.randomUUID();

        Instant now = Instant.parse(
                "2026-12-20T04:00:00Z"
        );

        product = new ProductResponse(
                productId,
                "SS-S24-256GB",
                "Samsung Galaxy S24",
                "Caffeine cache test",
                new BigDecimal("18000000"),
                Product.Status.ACTIVE,
                now,
                now
        );

        // Use a controllable time source.
        // Expiration tests do not need Thread.sleep().
        ticker = new MutableTicker();

        cache = Caffeine.newBuilder()
                .maximumSize(100)
                .expireAfterWrite(
                        Duration.ofSeconds(30)
                )
                .ticker(ticker)
                .recordStats()
                .build();
    }

    /**
     * Create another product DTO without using
     * PostgreSQL or ProductService.
     */
    private ProductResponse createProduct(int index) {

        return new ProductResponse(
                UUID.randomUUID(),
                "TEST-" + index,
                "Product " + index,
                "Caffeine test product",
                new BigDecimal("1000000"),
                Product.Status.ACTIVE,
                product.createdAt(),
                product.updatedAt()
        );
    }

    // ================================================
    // GROUP 1: BASIC CACHE OPERATIONS
    // ================================================

    /**
     * TC01 - Store and retrieve a product.
     *
     * Caffeine stores the Java object reference,
     * so no JSON serialization is required.
     */
    @Test
    void shouldStoreAndRetrieveProduct() {

        // Arrange
        cache.put(productId, product);

        // Act
        ProductResponse result =
                cache.getIfPresent(productId);

        // Assert
        assertNotNull(result);

        assertEquals(product, result);

        // Verify that the cached object is
        // the same Java object instance.
        assertSame(product, result);
    }

    /**
     * TC02 - A missing cache entry returns null.
     */
    @Test
    void shouldReturnNullWhenCacheMiss() {

        // Act
        ProductResponse result =
                cache.getIfPresent(productId);

        // Assert
        assertNull(result);

        assertEquals(
                1L,
                cache.stats().missCount()
        );
    }

    /**
     * TC03 - Explicit cache invalidation.
     *
     * Simulate invalidation after a product update.
     */
    @Test
    void shouldInvalidateCachedProduct() {

        // Arrange
        cache.put(productId, product);

        assertSame(
                product,
                cache.getIfPresent(productId)
        );

        // Act
        cache.invalidate(productId);

        // Assert
        assertNull(
                cache.getIfPresent(productId)
        );
    }

    // ================================================
    // GROUP 2: CACHE EXPIRATION
    // ================================================

    /**
     * TC04 - Expire after write.
     *
     * Entry expires 30 seconds after insertion,
     * regardless of how often it is read.
     */
    @Test
    void shouldExpireProductAfterWriteTtl() {

        // Arrange
        cache.put(productId, product);

        // Move time forward by 29 seconds.
        ticker.advance(Duration.ofSeconds(29));

        // Entry must still be available.
        assertSame(
                product,
                cache.getIfPresent(productId)
        );

        // Act: Move beyond the original 30s TTL.
        ticker.advance(Duration.ofSeconds(2));

        // Assert
        assertNull(
                cache.getIfPresent(productId)
        );

        cache.cleanUp();

        assertEquals(
                0L,
                cache.estimatedSize()
        );

        System.out.println(
                "EXPIRE AFTER WRITE TEST PASSED"
        );
    }

    /**
     * TC05 - Expire after access.
     *
     * A cache hit extends the expiration deadline.
     */
    @Test
    void shouldExtendExpirationAfterAccess() {

        // Arrange
        Cache<UUID, ProductResponse> accessCache =
                Caffeine.newBuilder()
                        .maximumSize(100)
                        .expireAfterAccess(
                                Duration.ofSeconds(30)
                        )
                        .ticker(ticker)
                        .build();

        accessCache.put(productId, product);

        // t = 20s: read and extend expiration.
        ticker.advance(Duration.ofSeconds(20));

        assertSame(
                product,
                accessCache.getIfPresent(productId)
        );

        // t = 40s: entry is still alive because
        // only 20s have passed since the last access.
        ticker.advance(Duration.ofSeconds(20));

        assertSame(
                product,
                accessCache.getIfPresent(productId)
        );

        // t = 71s: 31s without further access.
        ticker.advance(Duration.ofSeconds(31));

        // Assert
        assertNull(
                accessCache.getIfPresent(productId)
        );

        System.out.println(
                "EXPIRE AFTER ACCESS TEST PASSED"
        );
    }

    // ================================================
    // GROUP 3: CACHE EVICTION
    // ================================================

    /**
     * TC06 - Maximum size eviction.
     *
     * Insert 1000 entries into a cache that can
     * hold at most 100 entries after maintenance.
     *
     * Do not assert a specific eviction victim.
     * Caffeine does not implement pure FIFO or LRU.
     */
    @Test
    void shouldEvictEntriesWhenMaximumSizeExceeded() {

        // Arrange
        int maximumSize = 100;

        int insertedEntries = 1000;

        Cache<UUID, ProductResponse> boundedCache =
                Caffeine.newBuilder()
                        .maximumSize(maximumSize)
                        .recordStats()
                        .build();

        // Act
        for (int i = 0; i < insertedEntries; i++) {

            ProductResponse value =
                    createProduct(i);

            boundedCache.put(
                    value.id(),
                    value
            );
        }

        // Perform pending cache maintenance.
        boundedCache.cleanUp();

        long currentSize =
                boundedCache.estimatedSize();

        long evictionCount =
                boundedCache.stats()
                        .evictionCount();

        // Assert
        assertTrue(currentSize <= maximumSize);

        assertTrue(evictionCount > 0);

        System.out.println("""
                
                ========================================
                    CAFFEINE EVICTION TEST
                ========================================
                Inserted entries : %d
                Maximum size     : %d
                Remaining entries: %d
                Eviction count   : %d
                ========================================
                """.formatted(
                insertedEntries,
                maximumSize,
                currentSize,
                evictionCount
        ));
    }

    // ================================================
    // GROUP 4: CACHE STATISTICS
    // ================================================

    /**
     * TC07 - Verify hit count, miss count,
     * and calculated hit rate.
     *
     * Expected:
     * 1000 requests
     * 900 hits
     * 100 misses
     * 90% hit rate
     */
    @Test
    void shouldRecordCacheStatistics() {

        // Arrange
        cache.put(productId, product);

        UUID missingId = UUID.randomUUID();

        // Act
        for (int i = 0; i < 900; i++) {

            assertNotNull(
                    cache.getIfPresent(productId)
            );
        }

        for (int i = 0; i < 100; i++) {

            assertNull(
                    cache.getIfPresent(missingId)
            );
        }

        CacheStats stats = cache.stats();

        // Assert
        assertEquals(
                1000L,
                stats.requestCount()
        );

        assertEquals(
                900L,
                stats.hitCount()
        );

        assertEquals(
                100L,
                stats.missCount()
        );

        assertEquals(
                0.9,
                stats.hitRate(),
                0.000001
        );

        System.out.println("""
                
                ========================================
                    CAFFEINE STATISTICS TEST
                ========================================
                Requests : %d
                Hits     : %d
                Misses   : %d
                Hit rate : %.2f%%
                ========================================
                """.formatted(
                stats.requestCount(),
                stats.hitCount(),
                stats.missCount(),
                stats.hitRate() * 100
        ));
    }

    // ================================================
    // GROUP 5: ATOMIC CACHE LOADING
    // ================================================

    /**
     * TC08 - Load a missing product only once.
     *
     * Cache.get(key, mappingFunction) calculates
     * the value when the key is absent.
     */
    @Test
    void shouldLoadProductOnlyOnce() {

        // Arrange
        AtomicInteger databaseLoads =
                new AtomicInteger();

        int requests = 1000;

        // Act
        for (int i = 0; i < requests; i++) {

            ProductResponse response = cache.get(
                    productId,
                    id -> {

                        databaseLoads.incrementAndGet();

                        // Simulate a successful database read.
                        return product;
                    }
            );

            assertSame(product, response);
        }

        // Assert
        assertEquals(
                1,
                databaseLoads.get()
        );

        assertEquals(
                1L,
                cache.stats().loadSuccessCount()
        );

        assertEquals(
                999L,
                cache.stats().hitCount()
        );

        System.out.println("""
                
                ========================================
                    CAFFEINE ATOMIC LOADING TEST
                ========================================
                Requests : %d
                DB loads : %d
                Cache hits: %d
                ========================================
                """.formatted(
                requests,
                databaseLoads.get(),
                cache.stats().hitCount()
        ));
    }

    /**
     * TC09 - Concurrent loading of the same key.
     *
     * 1000 requests with 50 worker threads.
     *
     * A successful value must be calculated once
     * and reused by all other requests.
     */
    @Test
    void shouldPreventDuplicateConcurrentLoads()
            throws Exception {

        // Arrange
        int requests = 1000;

        int threads = 50;

        AtomicInteger databaseLoads =
                new AtomicInteger();

        ExecutorService executor =
                Executors.newFixedThreadPool(threads);

        CountDownLatch ready =
                new CountDownLatch(threads);

        CountDownLatch start =
                new CountDownLatch(1);

        List<Future<ProductResponse>> futures =
                new ArrayList<>();

        try {

            // Prepare all concurrent tasks.
            for (int i = 0; i < requests; i++) {

                futures.add(
                        executor.submit(() -> {

                            ready.countDown();

                            start.await();

                            return cache.get(
                                    productId,
                                    id -> {

                                        databaseLoads
                                                .incrementAndGet();

                                        // Simulate a small I/O delay
                                        // to increase concurrent overlap.
                                        try {

                                            Thread.sleep(20);

                                        } catch (
                                                InterruptedException ex
                                        ) {

                                            Thread.currentThread()
                                                    .interrupt();

                                            throw new IllegalStateException(
                                                    ex
                                            );
                                        }

                                        return product;
                                    }
                            );
                        })
                );
            }

            assertTrue(
                    ready.await(
                            5,
                            TimeUnit.SECONDS
                    )
            );

            long startTime = System.nanoTime();

            // Release workers simultaneously.
            start.countDown();

            long deadline = System.nanoTime()
                    + TimeUnit.SECONDS.toNanos(60);

            // Verify every response.
            for (Future<ProductResponse> future : futures) {

                long remaining =
                        deadline - System.nanoTime();

                assertTrue(
                        remaining > 0,
                        "Concurrent test timed out"
                );

                assertSame(
                        product,
                        future.get(
                                remaining,
                                TimeUnit.NANOSECONDS
                        )
                );
            }

            double durationMs =
                    (System.nanoTime() - startTime)
                            / 1_000_000.0;

            // Assert only one successful load.
            assertEquals(
                    1,
                    databaseLoads.get()
            );

            assertEquals(
                    1L,
                    cache.stats().loadSuccessCount()
            );

            System.out.println("""
                    
                    ========================================
                       CAFFEINE CONCURRENT LOADING TEST
                    ========================================
                    Requests      : %d
                    Threads       : %d
                    DB loads      : %d
                    Load successes: %d
                    Duration      : %.2f ms
                    Throughput    : %.2f req/s
                    ========================================
                    """.formatted(
                    requests,
                    threads,
                    databaseLoads.get(),
                    cache.stats().loadSuccessCount(),
                    durationMs,
                    requests * 1000.0 / durationMs
            ));

        } finally {

            start.countDown();

            executor.shutdownNow();

            assertTrue(
                    executor.awaitTermination(
                            10,
                            TimeUnit.SECONDS
                    )
            );
        }
    }

    // ================================================
    // GROUP 6: NEGATIVE CACHING
    // ================================================

    /**
     * TC10 - Cache a missing product using
     * ProductCacheResult.NOT_FOUND.
     *
     * Caffeine does not store null values.
     *
     * Reuse the three-state result type from
     * our existing Redis implementation.
     */
    @Test
    void shouldSupportNegativeCaching() {

        // Arrange
        Cache<UUID, ProductCacheResult> negativeCache =
                Caffeine.newBuilder()
                        .maximumSize(100)
                        .expireAfterWrite(
                                Duration.ofSeconds(30)
                        )
                        .ticker(ticker)
                        .recordStats()
                        .build();

        AtomicInteger databaseLoads =
                new AtomicInteger();

        int requests = 1000;

        // Act
        for (int i = 0; i < requests; i++) {

            ProductCacheResult result =
                    negativeCache.get(
                            productId,
                            id -> {

                                databaseLoads
                                        .incrementAndGet();

                                // Simulate confirmed missing product.
                                return ProductCacheResult.notFound();
                            }
                    );

            assertTrue(result.isNotFound());
        }

        // Assert
        assertEquals(
                1,
                databaseLoads.get()
        );

        assertEquals(
                999L,
                negativeCache.stats().hitCount()
        );

        // Advance beyond the negative cache TTL.
        ticker.advance(Duration.ofSeconds(31));

        assertNull(
                negativeCache.getIfPresent(productId)
        );

        System.out.println("""
                
                ========================================
                    CAFFEINE NEGATIVE CACHE TEST
                ========================================
                Requests           : %d
                DB loads           : %d
                Negative cache hits: %d
                Expiration verified: true
                ========================================
                """.formatted(
                requests,
                databaseLoads.get(),
                999
        ));
    }

    // ================================================
    // GROUP 7: CACHE INSTANCE ISOLATION
    // ================================================

    /**
     * TC11 - Local cache instance isolation.
     *
     * Two independent cache objects do not
     * automatically synchronize their contents.
     *
     * This simulates the isolation problem
     * between application instances.
     */
    @Test
    void shouldKeepLocalCacheInstancesIndependent() {

        // Arrange
        Cache<UUID, ProductResponse> instanceA =
                Caffeine.newBuilder()
                        .maximumSize(100)
                        .build();

        Cache<UUID, ProductResponse> instanceB =
                Caffeine.newBuilder()
                        .maximumSize(100)
                        .build();

        instanceA.put(productId, product);

        // Instance B has no cached product.
        assertNull(
                instanceB.getIfPresent(productId)
        );

        instanceB.put(productId, product);

        // Act: Invalidate only instance A.
        instanceA.invalidate(productId);

        // Assert
        assertNull(
                instanceA.getIfPresent(productId)
        );

        // Instance B still holds the old entry.
        assertSame(
                product,
                instanceB.getIfPresent(productId)
        );

        System.out.println(
                "LOCAL CACHE INSTANCE ISOLATION TEST PASSED"
        );
    }

    // ================================================
    // GROUP 8: PERFORMANCE EXPERIMENT
    // ================================================

    /**
     * TC12 - Measure warm local cache lookup.
     *
     * This is a simple educational benchmark,
     * not a production-grade JMH benchmark.
     *
     * No network or JSON serialization occurs.
     */
    @Test
    void shouldMeasureWarmLocalCachePerformance() {

        // Arrange
        Cache<UUID, ProductResponse> benchmarkCache =
                Caffeine.newBuilder()
                        .maximumSize(10_000)
                        .expireAfterWrite(
                                Duration.ofMinutes(5)
                        )
                        .recordStats()
                        .build();

        benchmarkCache.put(
                productId,
                product
        );

        int warmupRequests = 10_000;

        int requests = 100_000;

        // JVM warm-up.
        for (int i = 0; i < warmupRequests; i++) {

            assertSame(
                    product,
                    benchmarkCache.getIfPresent(
                            productId
                    )
            );
        }

        CacheStats before =
                benchmarkCache.stats();

        // Act: Measure warm cache reads.
        long startTime =
                System.nanoTime();

        for (int i = 0; i < requests; i++) {

            assertSame(
                    product,
                    benchmarkCache.getIfPresent(
                            productId
                    )
            );
        }

        long elapsedNanos =
                System.nanoTime() - startTime;

        double durationMs =
                elapsedNanos / 1_000_000.0;

        double averageLatencyMicros =
                elapsedNanos / (double) requests
                        / 1000.0;

        double averageLatencyMs =
                durationMs / requests;

        double throughput =
                requests * 1_000_000_000.0
                        / elapsedNanos;

        // Exclude warm-up statistics.
        CacheStats measuredStats =
                benchmarkCache.stats().minus(before);

        // Assert functional results, not speed.
        assertEquals(
                requests,
                measuredStats.hitCount()
        );

        assertEquals(
                0L,
                measuredStats.missCount()
        );

        System.out.println("""
                
                ============================================
                    CAFFEINE WARM CACHE PERFORMANCE TEST
                ============================================
                Requests          : %d
                Threads           : 1
                Warm-up requests  : %d
                Cache hits        : %d
                Cache misses      : %d
                Cache hit rate    : %.2f%%
                Duration          : %.4f ms
                Average latency   : %.6f ms
                Average latency   : %.4f us
                Throughput        : %.2f req/s
                ============================================
                """.formatted(
                requests,
                warmupRequests,
                measuredStats.hitCount(),
                measuredStats.missCount(),
                measuredStats.hitRate() * 100,
                durationMs,
                averageLatencyMs,
                averageLatencyMicros,
                throughput
        ));
    }

    // ================================================
    // TEST UTILITY: MUTABLE TICKER
    // ================================================

    /**
     * Controllable monotonic time source.
     *
     * Caffeine measures expiration using nanoseconds.
     *
     * This ticker allows tests to advance time
     * without waiting for real time to pass.
     */
    private static final class MutableTicker
            implements Ticker {

        private final AtomicLong nanos =
                new AtomicLong();

        @Override
        public long read() {

            return nanos.get();
        }

        public void advance(Duration duration) {

            if (duration.isNegative()) {

                throw new IllegalArgumentException(
                        "Ticker cannot move backwards"
                );
            }

            nanos.addAndGet(
                    duration.toNanos()
            );
        }
    }
}
