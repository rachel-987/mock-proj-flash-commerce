package fstr.mock.flash_commerce.catalog.integration;

import fstr.mock.flash_commerce.catalog.infrastructure.cache.CaffeineProductCacheAdapter;
import fstr.mock.flash_commerce.catalog.infrastructure.cache.MultiLevelProductCacheAdapter;
import fstr.mock.flash_commerce.catalog.application.port.out.ProductCache;
import fstr.mock.flash_commerce.catalog.infrastructure.cache.RedisProductCacheAdapter;

import fstr.mock.flash_commerce.catalog.application.dto.CreateProductRequest;
import fstr.mock.flash_commerce.catalog.application.dto.UpdateProductRequest;
import fstr.mock.flash_commerce.catalog.application.dto.ProductResponse;

import fstr.mock.flash_commerce.catalog.application.service.ProductService;
import fstr.mock.flash_commerce.catalog.application.service.ProductQueryService;

import fstr.mock.flash_commerce.shared.exception.BusinessException;
import fstr.mock.flash_commerce.shared.exception.ErrorCode;

import jakarta.persistence.EntityManagerFactory;

import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Integration tests for real multi-level caching.
 * <p>
 * L1: Real Caffeine.
 * L2: Real Redis.
 * Database: Real PostgreSQL.
 * <p>
 * Mockito spy observes Redis adapter invocations
 * without replacing its real behavior.
 * <p>
 * No test-level @Transactional is used because
 * cache invalidation must run after real commits.
 */
@SpringBootTest(properties = {"app.scheduling.enabled=false",

        "app.cache.product.local.enabled=true", "app.cache.product.local.maximum-size=10000", "app.cache.product.local.ttl=30s", "app.cache.product.local.negative-ttl=5s",

        "app.cache.product.ttl=5m", "app.cache.product.negative-ttl=30s", "app.cache.product.ttl-jitter=60s",

        "spring.jpa.show-sql=false", "spring.jpa.properties.hibernate.generate_statistics=true",

        "logging.level.org.hibernate.SQL=OFF", "logging.level.org.hibernate.stat=OFF", "logging.level.fstr.mock.flash_commerce.catalog.infrastructure.cache=INFO",
        "app.cache.product.invalidation.enabled=false",})
class MultiLevelProductCacheIntegrationTest {

    @Autowired
    private ProductService productService;

    @Autowired
    private ProductQueryService queryService;

    @Autowired
    private ProductCache productCache;

    @Autowired
    private CaffeineProductCacheAdapter localCache;

    @MockitoSpyBean
    private RedisProductCacheAdapter redisCache;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private Statistics statistics;

    private TransactionTemplate transactionTemplate;

    private final List<UUID> testProductIds = new ArrayList<>();

    // ================================================
    // TEST SETUP AND CLEANUP
    // ================================================

    @BeforeEach
    void setUp() {

        statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();

        assertTrue(statistics.isStatisticsEnabled());

        transactionTemplate = new TransactionTemplate(transactionManager);

        resetMeasurements();
    }

    @AfterEach
    void tearDown() {

        // Remove only cache entries created by this test.
        // Do not flush the entire Redis database.
        for (UUID productId : testProductIds) {

            productCache.evict(productId);
        }

        testProductIds.clear();

        resetMeasurements();
    }

    private void resetMeasurements() {

        statistics.clear();

        // Clear spy interactions without removing
        // real method behavior.
        clearInvocations(redisCache);
    }

    private long sqlCount() {

        return statistics.getPrepareStatementCount();
    }

    /**
     * Create a test product and reload its persisted state.
     *
     * Java Instant supports nanosecond precision, while
     * PostgreSQL timestamps support microsecond precision.
     *
     * Reloading the product ensures that expected test data
     * matches the actual persisted database representation.
     */
    private ProductResponse createProduct() {

        // Create and persist the product.
        ProductResponse created =
                productService.create(
                        new CreateProductRequest(
                                "TEST-" + UUID.randomUUID(),
                                "Samsung Galaxy S24",
                                "Multi-level integration test",
                                new BigDecimal("18000000")
                        )
                );

        // Register product ID for cache cleanup.
        testProductIds.add(created.id());

        // Reload directly from PostgreSQL.
        // Do not use queryService because it populates cache.
        return productService.getById(created.id());
    }

    private UpdateProductRequest updateRequest() {

        return new UpdateProductRequest("Samsung Galaxy S24 Updated", "Updated product description", new BigDecimal("17000000"));
    }

    private UUID createMissingId() {

        UUID id = UUID.randomUUID();

        testProductIds.add(id);

        return id;
    }

    // ================================================
    // GROUP 1: SPRING BEAN CONFIGURATION
    // ================================================

    /**
     * TC01 - Verify that ProductCache resolves
     * to the primary multi-level adapter.
     */
    @Test
    void shouldInjectMultiLevelCacheAsPrimaryBean() {

        assertInstanceOf(MultiLevelProductCacheAdapter.class, productCache);
    }

    // ================================================
    // GROUP 2: MULTI-LEVEL CACHE LOOKUP
    // ================================================

    /**
     * TC02 - Both cache levels miss.
     * <p>
     * Expected:
     * - Three Redis lookups: initial, local single-flight, and after acquiring the distributed lock.
     * - One SQL query.
     * - Populate L1 and L2.
     */
    @Test
    void shouldPopulateBothCacheLevelsFromDatabase() {

        // Arrange
        ProductResponse expected = createProduct();

        UUID id = expected.id();

        productCache.evict(id);

        resetMeasurements();

        // Act
        ProductResponse response = queryService.getById(id);

        // Assert
        assertEquals(expected, response);

        assertEquals(1L, sqlCount());

        verify(redisCache, times(3)).get(id);

        verify(redisCache, times(1)).put(expected);

        assertTrue(localCache.get(id).isHit());

        // This direct inspection occurs after verification
        // because it adds another Redis adapter lookup.
        assertTrue(redisCache.get(id).isHit());
    }

    /**
     * TC03 - Warm L1 must bypass both Redis and PostgreSQL.
     */
    @Test
    void shouldBypassRedisAndDatabaseWhenLocalCacheHits() {

        // Arrange
        ProductResponse expected = createProduct();

        UUID id = expected.id();

        queryService.getById(id);

        resetMeasurements();

        // Act
        int requests = 1000;

        long hitsBefore = localCache.stats().hitCount();

        for (int i = 0; i < requests; i++) {

            assertEquals(expected, queryService.getById(id));
        }

        long localHits = localCache.stats().hitCount() - hitsBefore;

        // Assert
        assertEquals(0L, sqlCount());

        assertEquals(requests, localHits);

        verifyNoInteractions(redisCache);

        System.out.println("""
                
                ============================================
                        L1 WARM CACHE TEST
                ============================================
                Requests          : %d
                Local cache hits  : %d
                SQL queries       : %d
                Redis lookups     : 0
                ============================================
                """.formatted(requests, localHits, sqlCount()));
    }

    /**
     * TC04 - L1 miss, Redis hit.
     * <p>
     * Redis should be accessed once and its value
     * promoted into Caffeine.
     */
    @Test
    void shouldPromoteRedisProductWhenLocalCacheMisses() {

        // Arrange
        ProductResponse expected = createProduct();

        UUID id = expected.id();

        redisCache.put(expected);

        localCache.evict(id);

        resetMeasurements();

        // Act
        ProductResponse response = queryService.getById(id);

        // Assert
        assertEquals(expected, response);

        assertEquals(0L, sqlCount());

        verify(redisCache, times(1)).get(id);

        verify(redisCache, never()).put(any());

        assertTrue(localCache.get(id).isHit());

        System.out.println("L2 TO L1 CACHE PROMOTION TEST PASSED");
    }

    /**
     * TC05 - After the first L2 hit, subsequent requests
     * must be served entirely from L1.
     */
    @Test
    void shouldAccessRedisOnlyOnceAfterLocalCachePromotion() {

        // Arrange
        ProductResponse expected = createProduct();

        UUID id = expected.id();

        redisCache.put(expected);

        localCache.evict(id);

        resetMeasurements();

        int requests = 1000;

        // Act
        for (int i = 0; i < requests; i++) {

            assertEquals(expected, queryService.getById(id));
        }

        // Assert
        assertEquals(0L, sqlCount());

        verify(redisCache, times(1)).get(id);

        verify(redisCache, never()).put(any());
    }

    // ================================================
    // GROUP 3: NEGATIVE CACHING
    // ================================================

    /**
     * TC06 - Cold missing ID populates both
     * negative cache levels.
     */
    @Test
    void shouldPopulateBothNegativeCacheLevels() {

        UUID missingId = createMissingId();

        resetMeasurements();

        BusinessException ex = assertThrows(BusinessException.class, () -> queryService.getById(missingId));

        assertEquals(ErrorCode.PRODUCT_NOT_FOUND, ex.getErrorCode());

        assertEquals(1L, sqlCount());

        verify(redisCache, times(3)).get(missingId);

        verify(redisCache, times(1)).putNotFound(missingId);

        assertTrue(localCache.get(missingId).isNotFound());

        assertTrue(redisCache.get(missingId).isNotFound());
    }

    /**
     * TC07 - L1 negative cache avoids Redis and SQL.
     */
    @Test
    void shouldBypassRedisForLocalNegativeCacheHits() {

        UUID missingId = createMissingId();

        // Preload a confirmed missing product.
        assertThrows(BusinessException.class, () -> queryService.getById(missingId));

        resetMeasurements();

        int requests = 1000;

        for (int i = 0; i < requests; i++) {

            BusinessException ex = assertThrows(BusinessException.class, () -> queryService.getById(missingId));

            assertEquals(ErrorCode.PRODUCT_NOT_FOUND, ex.getErrorCode());
        }

        assertEquals(0L, sqlCount());

        verifyNoInteractions(redisCache);

        System.out.println("""
                
                ============================================
                    L1 NEGATIVE CACHE TEST
                ============================================
                Requests          : %d
                Not found results : %d
                SQL queries       : %d
                Redis lookups     : 0
                ============================================
                """.formatted(requests, requests, sqlCount()));
    }

    /**
     * TC08 - Promote a Redis negative cache entry
     * into Caffeine without querying PostgreSQL.
     */
    @Test
    void shouldPromoteRedisNegativeCacheIntoLocalCache() {

        UUID missingId = createMissingId();

        redisCache.putNotFound(missingId);

        localCache.evict(missingId);

        resetMeasurements();

        BusinessException ex = assertThrows(BusinessException.class, () -> queryService.getById(missingId));

        assertEquals(ErrorCode.PRODUCT_NOT_FOUND, ex.getErrorCode());

        assertEquals(0L, sqlCount());

        verify(redisCache, times(1)).get(missingId);

        assertTrue(localCache.get(missingId).isNotFound());
    }

    // ================================================
    // GROUP 4: TRANSACTIONAL INVALIDATION
    // ================================================

    /**
     * TC09 - Product update must invalidate L1 and L2
     * after transaction commit.
     */
    @Test
    void shouldInvalidateBothCacheLevelsAfterProductUpdate() {

        ProductResponse original = createProduct();

        UUID id = original.id();

        queryService.getById(id);

        assertTrue(localCache.get(id).isHit());

        assertTrue(redisCache.get(id).isHit());

        // Update database and commit.
        productService.update(id, updateRequest());

        assertTrue(localCache.get(id).isMiss());

        assertTrue(redisCache.get(id).isMiss());

        resetMeasurements();

        ProductResponse updated = queryService.getById(id);

        assertEquals(new BigDecimal("17000000"), updated.price());

        assertEquals(1L, sqlCount());

        assertTrue(localCache.get(id).isHit());

        assertTrue(redisCache.get(id).isHit());

        System.out.println("DUAL-LEVEL INVALIDATION TEST PASSED");
    }

    /**
     * TC10 - Rolled-back updates must not
     * invalidate either cache level.
     */
    @Test
    void shouldKeepBothCacheLevelsWhenUpdateRollsBack() {

        ProductResponse original = createProduct();

        UUID id = original.id();

        queryService.getById(id);

        transactionTemplate.executeWithoutResult(status -> {

            productService.update(id, updateRequest());

            // Cache invalidation must wait for commit.
            assertTrue(localCache.get(id).isHit());

            assertTrue(redisCache.get(id).isHit());

            status.setRollbackOnly();
        });

        resetMeasurements();

        assertEquals(original, queryService.getById(id));

        assertEquals(0L, sqlCount());

        verifyNoInteractions(redisCache);

        // Verify the distributed cache is unchanged.
        assertEquals(original, redisCache.get(id).product());
    }

    // ================================================
    // GROUP 5: BUSINESS READ BYPASS
    // ================================================

    /**
     * TC11 - Business reads must bypass both cache levels.
     * <p>
     * Manually populate stale cache data, then verify
     * ProductService still reads the source of truth.
     */
    @Test
    void shouldBypassBothCacheLevelsForBusinessRead() {

        ProductResponse actual = createProduct();

        UUID id = actual.id();

        ProductResponse stale = new ProductResponse(id, actual.sku(), actual.name(), actual.description(), new BigDecimal("1000000"), actual.status(), actual.createdAt(), actual.updatedAt());

        productCache.put(stale);

        resetMeasurements();

        ProductResponse cached = queryService.getById(id);

        assertEquals(stale.price(), cached.price());

        assertEquals(0L, sqlCount());

        verifyNoInteractions(redisCache);

        ProductResponse business = productService.getById(id);

        assertEquals(actual.price(), business.price());

        assertEquals(1L, sqlCount());

        verifyNoInteractions(redisCache);

        System.out.println("MULTI-LEVEL BUSINESS BYPASS TEST PASSED");
    }

    // ================================================
    // GROUP 6: PERFORMANCE BENCHMARK
    // ================================================

    /**
     * TC12 - Compare three read strategies:
     * <p>
     * 1. PostgreSQL direct read.
     * 2. Redis-only read.
     * 3. Caffeine + Redis multi-level read.
     * <p>
     * All strategies retrieve the same DTO
     * and use the same request count.
     */
    @Test
    void shouldCompareDatabaseRedisAndLocalCachePerformance() {

        ProductResponse expected = createProduct();

        UUID id = expected.id();

        int requests = 1000;

        int warmupRequests = 100;

        productCache.put(expected);

        Supplier<ProductResponse> databaseRead = () -> productService.getById(id);

        Supplier<ProductResponse> redisRead = () -> {

            var result = redisCache.get(id);

            assertTrue(result.isHit());

            return result.product();
        };

        Supplier<ProductResponse> multiLevelRead = () -> queryService.getById(id);

        // Warm up all three read strategies.
        for (int i = 0; i < warmupRequests; i++) {

            assertEquals(expected, databaseRead.get());

            assertEquals(expected, redisRead.get());

            assertEquals(expected, multiLevelRead.get());
        }

        // Scenario 1: PostgreSQL.
        resetMeasurements();

        double databaseDuration = benchmark(requests, expected, databaseRead);

        long databaseSql = sqlCount();

        assertEquals(requests, databaseSql);

        verifyNoInteractions(redisCache);

        // Scenario 2: Redis warm cache.
        resetMeasurements();

        double redisDuration = benchmark(requests, expected, redisRead);

        long redisSql = sqlCount();

        assertEquals(0L, redisSql);

        verify(redisCache, times(requests)).get(id);

        // Scenario 3: Warm Caffeine L1.
        localCache.put(expected);

        resetMeasurements();

        double localDuration = benchmark(requests, expected, multiLevelRead);

        long localSql = sqlCount();

        assertEquals(0L, localSql);

        verifyNoInteractions(redisCache);

        // Print measured results.
        System.out.println("""
                
                ============================================
                    MULTI-LEVEL CACHE PERFORMANCE TEST
                ============================================
                Requests per scenario : %d
                Threads               : 1
                Warm-up requests      : %d
                
                POSTGRESQL DIRECT READ
                --------------------------------------------
                SQL queries           : %d
                Redis lookups         : 0
                Duration              : %.4f ms
                Average latency       : %.6f ms
                Throughput            : %.2f req/s
                
                REDIS WARM CACHE
                --------------------------------------------
                SQL queries           : %d
                Redis lookups         : %d
                Duration              : %.4f ms
                Average latency       : %.6f ms
                Throughput            : %.2f req/s
                
                MULTI-LEVEL WARM CACHE
                --------------------------------------------
                SQL queries           : %d
                Redis lookups         : 0
                Duration              : %.4f ms
                Average latency       : %.6f ms
                Throughput            : %.2f req/s
                
                COMPARISON
                --------------------------------------------
                Redis calls avoided   : %d
                Redis call reduction  : 100%%
                Redis vs DB speedup   : %.2fx
                Local vs Redis speedup: %.2fx
                Local vs DB speedup   : %.2fx
                ============================================
                """.formatted(requests, warmupRequests,

                databaseSql, databaseDuration, databaseDuration / requests, requests * 1000.0 / databaseDuration,

                redisSql, requests, redisDuration, redisDuration / requests, requests * 1000.0 / redisDuration,

                localSql, localDuration, localDuration / requests, requests * 1000.0 / localDuration,

                requests, databaseDuration / redisDuration, redisDuration / localDuration, databaseDuration / localDuration));

        // Assert functional correctness and call counts.
        // Never assert a fixed performance speedup.
    }

    /**
     * Measure the duration of sequential reads.
     */
    private double benchmark(int requests, ProductResponse expected, Supplier<ProductResponse> action) {

        long start = System.nanoTime();

        for (int i = 0; i < requests; i++) {

            assertEquals(expected, action.get());
        }

        return (System.nanoTime() - start) / 1_000_000.0;
    }
}
