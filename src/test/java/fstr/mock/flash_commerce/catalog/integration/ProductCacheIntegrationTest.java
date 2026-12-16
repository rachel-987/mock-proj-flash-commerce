package fstr.mock.flash_commerce.catalog.integration;

import fstr.mock.flash_commerce.catalog.application.port.out.ProductCache;
import fstr.mock.flash_commerce.catalog.application.dto.CreateProductRequest;
import fstr.mock.flash_commerce.catalog.application.dto.UpdateProductRequest;
import fstr.mock.flash_commerce.catalog.application.dto.ProductResponse;
import fstr.mock.flash_commerce.catalog.application.event.ProductChangedEvent;
import fstr.mock.flash_commerce.catalog.domain.model.Product;
import fstr.mock.flash_commerce.catalog.application.service.ProductService;
import fstr.mock.flash_commerce.catalog.application.service.ProductQueryService;

import fstr.mock.flash_commerce.shared.exception.BusinessException;
import fstr.mock.flash_commerce.shared.exception.ErrorCode;

import fstr.mock.flash_commerce.catalog.infrastructure.cache.RedisProductCacheAdapter;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.bean.override.convention.TestBean;
import jakarta.persistence.EntityManagerFactory;
import org.springframework.context.ApplicationEventPublisher;

import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.IntConsumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.mockito.Mock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.core.StringRedisTemplate;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
        "app.scheduling.enabled=false",
        "app.cache.product.ttl=5m",
        "spring.jpa.show-sql=false",
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "logging.level.org.hibernate.SQL=OFF",
        "logging.level.org.hibernate.stat=OFF",
        "logging.level.fstr.mock.flash_commerce.catalog.infrastructure.cache=INFO",
        "app.cache.product.ttl-jitter=60s",
        "app.cache.product.negative-ttl=30s",
        "app.cache.product.local.enabled=false",
        "app.cache.product.invalidation.enabled=false"})
class ProductCacheIntegrationTest {

    private static final BigDecimal ORIGINAL_PRICE = new BigDecimal("18000000");

    private static final BigDecimal UPDATED_PRICE = new BigDecimal("17000000");

    private static final String CACHE_PREFIX = "fc:catalog:product:v1:";

    @Autowired
    private ApplicationEventPublisher eventPublisher;

    @Autowired
    private ProductService productService;

    @Autowired
    private ProductQueryService queryService;

    @Autowired
    private ProductCache productCache;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JsonMapper jsonMapper;

    private Statistics statistics;

    private TransactionTemplate transactionTemplate;

    private final List<String> testKeys = new ArrayList<>();

    // ========================================
    // SETUP & CLEANUP
    // ========================================

    @BeforeEach
    void setUp() {

        statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();

        assertTrue(statistics.isStatisticsEnabled());

        statistics.clear();

        transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @AfterEach
    void cleanUp() {

        if (!testKeys.isEmpty()) {
            redisTemplate.delete(testKeys);
        }

        statistics.clear();
    }

    // ========================================
    // TEST HELPERS
    // ========================================

    private ProductResponse createProduct() {

        ProductResponse product = productService.create(new CreateProductRequest("TEST-" + UUID.randomUUID(), "Samsung Galaxy S24", "Product cache integration test", ORIGINAL_PRICE));

        testKeys.add(cacheKey(product.id()));

        return product;
    }

    private UpdateProductRequest updateRequest() {

        return new UpdateProductRequest("Samsung Galaxy S24 Updated", "Updated description", UPDATED_PRICE);
    }

    private String cacheKey(UUID productId) {

        return CACHE_PREFIX + productId;
    }

    private boolean cacheExists(UUID productId) {

        return Boolean.TRUE.equals(redisTemplate.hasKey(cacheKey(productId)));
    }

    private ProductResponse getCachedProduct(UUID productId) {

        String json = redisTemplate.opsForValue().get(cacheKey(productId));

        assertNotNull(json, "Product cache does not exist");

        return jsonMapper.readValue(json, ProductResponse.class);
    }

    private long sqlCount() {

        return statistics.getPrepareStatementCount();
    }

    // ========================================
    // TC01 - CACHE MISS
    // ========================================

    @Test
    void shouldLoadProductFromDatabaseAndPopulateCache() {

        ProductResponse product = createProduct();

        assertFalse(cacheExists(product.id()));

        statistics.clear();

        ProductResponse response = queryService.getById(product.id());

        long queries = sqlCount();

        assertEquals(product.id(), response.id());

        assertEquals(ORIGINAL_PRICE, response.price());

        assertEquals(1L, queries);

        assertTrue(cacheExists(product.id()));

        assertEquals(response, getCachedProduct(product.id()));
    }

    // ========================================
    // TC02 - CACHE HIT
    // ========================================

    @Test
    void shouldReturnCachedProductWithoutSqlQuery() {

        ProductResponse product = createProduct();

        // First request: Cache Miss
        ProductResponse first = queryService.getById(product.id());

        assertTrue(cacheExists(product.id()));

        statistics.clear();

        // Second request: Cache Hit
        ProductResponse second = queryService.getById(product.id());

        long queries = sqlCount();

        assertEquals(first, second);

        assertEquals(0L, queries, "Cache Hit should not execute SQL");

        System.out.println("CACHE HIT SQL COUNT: " + queries);
    }

    // ========================================
    // TC03 - CACHE TTL
    // ========================================

    @Test
    void shouldPopulateCacheWithCorrectTtl() {

        ProductResponse product = createProduct();

        queryService.getById(product.id());

        Long ttl = redisTemplate.getExpire(cacheKey(product.id()), TimeUnit.SECONDS);

        assertNotNull(ttl);

        assertTrue(ttl > 0);

        assertTrue(ttl <= 360);

        System.out.println("PRODUCT CACHE TTL: " + ttl + " seconds");
    }

    // ========================================
    // TC04 - UPDATE INVALIDATION
    // ========================================

    @Test
    void shouldInvalidateCacheAfterProductUpdate() {

        ProductResponse product = createProduct();

        queryService.getById(product.id());

        assertTrue(cacheExists(product.id()));

        assertEquals(ORIGINAL_PRICE, getCachedProduct(product.id()).price());

        productService.update(product.id(), updateRequest());

        // Transaction committed, listener evicted cache.
        assertFalse(cacheExists(product.id()));

        statistics.clear();

        ProductResponse updated = queryService.getById(product.id());

        long queries = sqlCount();

        assertEquals(UPDATED_PRICE, updated.price());

        assertEquals("Samsung Galaxy S24 Updated", updated.name());

        assertEquals(1L, queries);

        assertEquals(UPDATED_PRICE, getCachedProduct(product.id()).price());
    }

    // ========================================
    // TC05 - DEACTIVATE INVALIDATION
    // ========================================

    @Test
    void shouldInvalidateCacheAfterProductDeactivation() {

        ProductResponse product = createProduct();

        queryService.getById(product.id());

        assertEquals(Product.Status.ACTIVE, getCachedProduct(product.id()).status());

        productService.deactivate(product.id());

        assertFalse(cacheExists(product.id()));

        ProductResponse response = queryService.getById(product.id());

        assertEquals(Product.Status.INACTIVE, response.status());

        assertEquals(Product.Status.INACTIVE, getCachedProduct(product.id()).status());
    }

    // ========================================
    // TC06 - ACTIVATE INVALIDATION
    // ========================================

    @Test
    void shouldInvalidateCacheAfterProductActivation() {

        ProductResponse product = createProduct();

        productService.deactivate(product.id());

        queryService.getById(product.id());

        assertEquals(Product.Status.INACTIVE, getCachedProduct(product.id()).status());

        productService.activate(product.id());

        assertFalse(cacheExists(product.id()));

        ProductResponse response = queryService.getById(product.id());

        assertEquals(Product.Status.ACTIVE, response.status());

        assertEquals(Product.Status.ACTIVE, getCachedProduct(product.id()).status());
    }

    // ========================================
    // TC07 - TRANSACTION ROLLBACK
    // ========================================

    @Test
    void shouldKeepCacheWhenProductUpdateRolledBack() {

        ProductResponse product = createProduct();

        ProductResponse original = queryService.getById(product.id());

        assertTrue(cacheExists(product.id()));

        transactionTemplate.executeWithoutResult(status -> {

            productService.update(product.id(), updateRequest());

            // DB update chưa commit.
            // Cache cũ vẫn phải tồn tại.
            assertTrue(cacheExists(product.id()));

            assertEquals(ORIGINAL_PRICE, getCachedProduct(product.id()).price());

            // Cố tình rollback toàn bộ transaction.
            status.setRollbackOnly();
        });

        // AFTER_COMMIT listener không được thực thi.
        assertTrue(cacheExists(product.id()));

        ProductResponse cached = getCachedProduct(product.id());

        assertEquals(original, cached);

        ProductResponse fromDatabase = productService.getById(product.id());

        assertEquals(ORIGINAL_PRICE, fromDatabase.price());

        assertEquals("Samsung Galaxy S24", fromDatabase.name());

        System.out.println("CACHE ROLLBACK TEST PASSED");
    }

    // ========================================
    // TC08 - TRANSACTION COMMIT
    // ========================================

    @Test
    void shouldEvictCacheOnlyAfterTransactionCommits() {

        ProductResponse product = createProduct();

        queryService.getById(product.id());

        assertTrue(cacheExists(product.id()));

        transactionTemplate.executeWithoutResult(status -> {

            productService.update(product.id(), updateRequest());

            // ProductService.update() đã return
            // nhưng outer transaction chưa commit.

            assertTrue(cacheExists(product.id()), "Cache must not be evicted before commit");

            assertEquals(ORIGINAL_PRICE, getCachedProduct(product.id()).price());
        });

        // Outer transaction đã commit.
        assertFalse(cacheExists(product.id()), "Cache must be evicted after commit");

        ProductResponse updated = queryService.getById(product.id());

        assertEquals(UPDATED_PRICE, updated.price());

        System.out.println("AFTER COMMIT INVALIDATION TEST PASSED");
    }

    // ========================================
    // TC09 - PRODUCT NOT FOUND
    // ========================================

    @Test
    void shouldCacheNonExistentProductAsNegativeEntry() {

        UUID missingId = UUID.randomUUID();

        testKeys.add(cacheKey(missingId));

        statistics.clear();

        BusinessException ex = assertThrows(BusinessException.class, () -> queryService.getById(missingId));

        assertEquals(ErrorCode.PRODUCT_NOT_FOUND, ex.getErrorCode());

        assertEquals(1L, sqlCount());

        assertTrue(cacheExists(missingId));

        assertEquals("__NOT_FOUND__", redisTemplate.opsForValue().get(cacheKey(missingId)));

        assertTrue(productCache.get(missingId).isNotFound());
    }

    // ========================================
    // TC10 - INVALID CACHED JSON
    // ========================================

    @Test
    void shouldFallbackToDatabaseWhenCachedJsonIsInvalid() {

        ProductResponse product = createProduct();

        // Cố tình ghi JSON lỗi vào Redis.
        redisTemplate.opsForValue().set(cacheKey(product.id()), "INVALID_JSON", Duration.ofMinutes(5));

        statistics.clear();

        ProductResponse response = queryService.getById(product.id());

        long queries = sqlCount();

        assertEquals(product.id(), response.id());

        assertEquals(ORIGINAL_PRICE, response.price());

        assertEquals(1L, queries);

        // Cache lỗi phải được thay thế bằng JSON hợp lệ.
        assertEquals(response, getCachedProduct(product.id()));
    }

    // ========================================
    // TC11 - BUSINESS READ BYPASSES CACHE
    // ========================================

    @Test
    void shouldReadLatestDatabaseStateForBusinessOperations() {

        ProductResponse product = createProduct();

        ProductResponse fromDatabase = productService.getById(product.id());

        // Cố tình tạo cache có giá và trạng thái cũ/sai.
        ProductResponse staleProduct = new ProductResponse(fromDatabase.id(), fromDatabase.sku(), fromDatabase.name(), fromDatabase.description(), new BigDecimal("1000000"), Product.Status.INACTIVE, fromDatabase.createdAt(), fromDatabase.updatedAt());

        productCache.put(staleProduct);

        statistics.clear();

        ProductResponse cachedResponse = queryService.getById(product.id());

        assertEquals(new BigDecimal("1000000"), cachedResponse.price());

        assertEquals(Product.Status.INACTIVE, cachedResponse.status());

        assertEquals(0L, sqlCount());

        // Business read phải bỏ qua Redis.
        statistics.clear();

        ProductResponse businessResponse = productService.getById(product.id());

        assertEquals(ORIGINAL_PRICE, businessResponse.price());

        assertEquals(Product.Status.ACTIVE, businessResponse.status());

        assertEquals(1L, sqlCount());

        System.out.println("BUSINESS READ BYPASS CACHE TEST PASSED");
    }

    // ========================================
    // TC12 - PERFORMANCE BENCHMARK
    // ========================================

    @Test
    void shouldReduceSqlQueriesUsingCacheAside() {

        ProductResponse product = createProduct();

        UUID productId = product.id();

        int requests = 1000;

        int warmupRequests = 100;

        // ------------------------------------
        // JVM / CONNECTION WARM-UP
        // ------------------------------------

        for (int i = 0; i < warmupRequests; i++) {

            productService.getById(productId);

            queryService.getById(productId);
        }

        ProductResponse expected = productService.getById(productId);

        // ------------------------------------
        // WITHOUT CACHE
        // ------------------------------------

        productCache.evict(productId);

        assertFalse(cacheExists(productId));

        BenchmarkResult withoutCache = benchmark(requests, expected, () -> productService.getById(productId));

        // ------------------------------------
        // WITH CACHE - COLD START
        // ------------------------------------

        productCache.evict(productId);

        assertFalse(cacheExists(productId));

        BenchmarkResult withCache = benchmark(requests, expected, () -> queryService.getById(productId));

        // ------------------------------------
        // WITH CACHE - WARM START
        // ------------------------------------

        assertTrue(cacheExists(productId));

        BenchmarkResult warmCache = benchmark(requests, expected, () -> queryService.getById(productId));

        // ------------------------------------
        // CALCULATE METRICS
        // ------------------------------------

        long savedQueries = withoutCache.sqlQueries() - withCache.sqlQueries();

        double queryReduction = savedQueries * 100.0 / withoutCache.sqlQueries();

        // Trong workload này, mỗi Cache Miss
        // thực hiện đúng một SQL statement.
        double hitRate = (requests - withCache.sqlQueries()) * 100.0 / requests;

        double speedup = withoutCache.durationMs() / withCache.durationMs();

        double warmSpeedup = withoutCache.durationMs() / warmCache.durationMs();

        // ------------------------------------
        // PRINT RESULTS
        // ------------------------------------

        System.out.println("""
                
                ============================================
                      PRODUCT CACHE PERFORMANCE TEST
                ============================================
                Requests per scenario : %d
                Threads               : 1
                Warm-up requests      : %d per strategy
                
                WITHOUT CACHE
                --------------------------------------------
                SQL queries           : %d
                Duration              : %.2f ms
                Average latency       : %.4f ms
                Throughput            : %.2f req/s
                
                WITH CACHE - COLD START
                --------------------------------------------
                SQL queries           : %d
                Duration              : %.2f ms
                Average latency       : %.4f ms
                Throughput            : %.2f req/s
                
                WITH CACHE - WARM START
                --------------------------------------------
                SQL queries           : %d
                Duration              : %.2f ms
                Average latency       : %.4f ms
                Throughput            : %.2f req/s
                
                COMPARISON
                --------------------------------------------
                SQL queries saved     : %d
                SQL query reduction   : %.2f%%
                Estimated hit rate    : %.2f%%
                Cold cache speedup    : %.2fx
                Warm cache speedup    : %.2fx
                ============================================
                """.formatted(requests, warmupRequests,

                withoutCache.sqlQueries(), withoutCache.durationMs(), withoutCache.averageLatency(), withoutCache.throughput(),

                withCache.sqlQueries(), withCache.durationMs(), withCache.averageLatency(), withCache.throughput(),

                warmCache.sqlQueries(), warmCache.durationMs(), warmCache.averageLatency(), warmCache.throughput(),

                savedQueries, queryReduction, hitRate, speedup, warmSpeedup));

        // ------------------------------------
        // ASSERT CORRECTNESS
        // ------------------------------------

        assertAll(

                () -> assertEquals(1000L, withoutCache.sqlQueries()),

                () -> assertEquals(1L, withCache.sqlQueries()),

                () -> assertEquals(0L, warmCache.sqlQueries()),

                () -> assertTrue(cacheExists(productId)));
    }

    // ========================================
    // BENCHMARK HELPER
    // ========================================

    private BenchmarkResult benchmark(int requests, ProductResponse expected, Supplier<ProductResponse> action) {

        statistics.clear();

        long startTime = System.nanoTime();

        for (int i = 0; i < requests; i++) {

            ProductResponse response = action.get();

            assertEquals(expected, response);
        }

        long elapsedNanos = System.nanoTime() - startTime;

        double durationMs = elapsedNanos / 1_000_000.0;

        return new BenchmarkResult(requests, sqlCount(), durationMs);
    }

    private record BenchmarkResult(int requests, long sqlQueries, double durationMs) {

        double averageLatency() {

            return durationMs / requests;
        }

        double throughput() {

            return requests * 1000.0 / durationMs;
        }
    }

    // ========================================
// TC13 - CACHE STAMPEDE
// ========================================

    @Test
    void shouldDemonstrateCacheStampede() throws Exception {

        ProductResponse product = createProduct();

        UUID productId = product.id();

        int requests = 1000;
        int threads = 50;

        // Warm up Database and Redis connections.
        ProductResponse expected = queryService.getById(productId);

        // Simulate a hot key becoming unavailable.
        productCache.evict(productId);

        assertFalse(cacheExists(productId));

        statistics.clear();

        double durationMs = runCacheConcurrent(requests, threads, index -> {

            ProductResponse response = queryService.getById(productId);

            assertEquals(expected, response);
        });

        long queries = sqlCount();

        long redundantQueries = queries - 1;

        double amplification = queries;

        System.out.println("""
                
                ============================================
                        CACHE STAMPEDE TEST
                ============================================
                Requests              : %d
                Threads               : %d
                Unique products       : 1
                Successful requests   : %d
                SQL queries           : %d
                Expected ideal SQL    : 1
                Redundant SQL queries : %d
                DB amplification      : %.2fx
                Duration              : %.2f ms
                Throughput            : %.2f req/s
                Cache populated       : %s
                ============================================
                """.formatted(requests, threads, requests, queries, redundantQueries, amplification, durationMs, requests * 1000.0 / durationMs, cacheExists(productId)));

        // All requests must return correct data.
        // Exact query count depends on thread scheduling.
        assertEquals(1L, queries, "Single Flight should load the hot key only once");

        assertTrue(cacheExists(productId));
    }

// ========================================
// TC14 - CACHE PENETRATION - SAME ID
// ========================================

    @Test
    void shouldDemonstrateCachePenetration() {

        UUID missingId = UUID.randomUUID();

        testKeys.add(cacheKey(missingId));

        int requests = 1000;

        assertFalse(cacheExists(missingId));

        statistics.clear();

        long startTime = System.nanoTime();

        int notFound = 0;

        for (int i = 0; i < requests; i++) {

            BusinessException ex = assertThrows(BusinessException.class, () -> queryService.getById(missingId));

            assertEquals(ErrorCode.PRODUCT_NOT_FOUND, ex.getErrorCode());

            notFound++;
        }

        double durationMs = (System.nanoTime() - startTime) / 1_000_000.0;

        long queries = sqlCount();

        System.out.println("""
                
                ============================================
                        CACHE PENETRATION TEST
                ============================================
                Requests              : %d
                Threads               : 1
                Unique missing IDs    : 1
                Product not found     : %d
                SQL queries           : %d
                Expected ideal SQL    : 1
                Redundant SQL queries : %d
                Cache populated       : %s
                Duration              : %.2f ms
                ============================================
                """.formatted(requests, notFound, queries, queries - 1, cacheExists(missingId), durationMs));

        assertEquals(requests, notFound);

        assertEquals(1L, queries, "Negative Cache should prevent repeated SQL queries");

        assertTrue(cacheExists(missingId));

        assertTrue(productCache.get(missingId).isNotFound());
    }

// ========================================
// TC15 - CACHE PENETRATION - RANDOM IDs
// ========================================

    @Test
    void shouldDemonstrateRandomIdPenetration() {

        int requests = 100;

        statistics.clear();

        long startTime = System.nanoTime();

        int notFound = 0;

        for (int i = 0; i < requests; i++) {

            UUID missingId = UUID.randomUUID();

            testKeys.add(cacheKey(missingId));

            BusinessException ex = assertThrows(BusinessException.class, () -> queryService.getById(missingId));

            assertEquals(ErrorCode.PRODUCT_NOT_FOUND, ex.getErrorCode());

            notFound++;
        }

        double durationMs = (System.nanoTime() - startTime) / 1_000_000.0;

        long queries = sqlCount();

        System.out.println("""
                
                ============================================
                    RANDOM ID CACHE PENETRATION TEST
                ============================================
                Requests              : %d
                Unique missing IDs    : %d
                Product not found     : %d
                SQL queries           : %d
                Duration              : %.2f ms
                ============================================
                """.formatted(requests, requests, notFound, queries, durationMs));

        assertEquals(requests, notFound);

        assertEquals(requests, queries);
    }

    // ========================================
    // TC16 - CACHE AVALANCHE
    // ========================================
    @Test
    void shouldDemonstrateCacheAvalanche() throws Exception {

        int productCount = 30;

        int requests = 1000;

        int threads = 50;

        List<ProductResponse> products = new ArrayList<>();

        // ------------------------------------
        // CREATE PRODUCTS AND WARM UP CACHE
        // ------------------------------------
        for (int i = 0; i < productCount; i++) {
            ProductResponse created = createProduct();
            ProductResponse cached = queryService.getById(created.id());
            products.add(cached);

            assertTrue(cacheExists(created.id()));
        }

        // ------------------------------------
        // BEFORE EXPIRATION - WARM CACHE
        // ------------------------------------
        statistics.clear();

        double warmDuration = runCacheConcurrent(requests, threads, index -> {

            ProductResponse expected = products.get(index % productCount);

            ProductResponse actual = queryService.getById(expected.id());

            assertEquals(expected, actual);
        });

        long warmQueries = sqlCount();

        assertEquals(0L, warmQueries);

        // ------------------------------------
        // SET SAME EXPIRATION TIME
        // ------------------------------------

        Instant expirationTime = Instant.now().plusSeconds(5);

        for (ProductResponse product : products) {

            // expireAt: Thiết lập thời gian hết hạn tương đối kể từ lúc thực hiện command.
            Boolean result = redisTemplate.expireAt(cacheKey(product.id()), Date.from(expirationTime));

            assertEquals(Boolean.TRUE, result);
        }

        // ------------------------------------
        // WAIT UNTIL ALL CACHE KEYS EXPIRE
        // ------------------------------------

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);

        while (System.nanoTime() < deadline) {

            boolean allExpired = products.stream().noneMatch(p -> cacheExists(p.id()));

            if (allExpired) {

                break;
            }

            Thread.sleep(50);
        }

        long expiredKeys = products.stream().filter(p -> !cacheExists(p.id())).count();

        assertEquals(productCount, expiredKeys);

        // ------------------------------------
        // AFTER EXPIRATION - CACHE AVALANCHE
        // ------------------------------------

        statistics.clear();

        double coldDuration = runCacheConcurrent(requests, threads, index -> {

            ProductResponse expected = products.get(index % productCount);

            ProductResponse actual = queryService.getById(expected.id());

            assertEquals(expected, actual);
        });

        long coldQueries = sqlCount();

        double slowdown = coldDuration / warmDuration;

        System.out.println("""
                
                ============================================
                        CACHE AVALANCHE TEST
                ============================================
                Unique products       : %d
                Requests per scenario : %d
                Threads               : %d
                Expired cache keys    : %d
                
                BEFORE EXPIRATION
                --------------------------------------------
                SQL queries           : %d
                Duration              : %.2f ms
                Throughput            : %.2f req/s
                
                AFTER EXPIRATION
                --------------------------------------------
                SQL queries           : %d
                Duration              : %.2f ms
                Throughput            : %.2f req/s
                
                COMPARISON
                --------------------------------------------
                Additional SQL queries: %d
                Minimum required SQL  : %d
                Redundant SQL queries : %d
                Slowdown              : %.2fx
                ============================================
                """.formatted(productCount, requests, threads, expiredKeys,

                warmQueries, warmDuration, requests * 1000.0 / warmDuration,

                coldQueries, coldDuration, requests * 1000.0 / coldDuration,

                coldQueries - warmQueries, productCount, coldQueries - productCount, slowdown));

        assertEquals(productCount, coldQueries, "Each expired product should be loaded only once");

        for (ProductResponse product : products) {

            assertTrue(cacheExists(product.id()));
        }
    }

// ========================================
// CONCURRENT TEST HELPER
// ========================================

    private double runCacheConcurrent(int requests, int threads, IntConsumer action) throws Exception {

        ExecutorService executor = Executors.newFixedThreadPool(threads);

        // ready: đảm bảo 50 worker threads đầu tiên đã được khởi động và đi đến điểm chờ
        CountDownLatch ready = new CountDownLatch(threads);

        // start: giải phóng chúng gần như cùng lúc
        CountDownLatch start = new CountDownLatch(1);

        List<Future<?>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < requests; i++) {
                final int index = i;
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    action.accept(index);
                    return null;
                }));
            }

            assertTrue(ready.await(10, TimeUnit.SECONDS), "Worker threads did not become ready");

            long startTime = System.nanoTime();

            start.countDown();

            long deadline = startTime + TimeUnit.SECONDS.toNanos(120);

            for (Future<?> future : futures) {
                long remaining = deadline - System.nanoTime();
                assertTrue(remaining > 0, "Concurrent test timed out");
                future.get(remaining, TimeUnit.NANOSECONDS);
            }

            return (System.nanoTime() - startTime) / 1_000_000.0;

        } finally {

            start.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS), "Executor did not terminate");
        }
    }

    // ========================================
// TC17 - NEGATIVE CACHE TTL
// ========================================

    @Test
    void shouldConfigureShortNegativeCacheTtl() {

        UUID missingId = UUID.randomUUID();

        testKeys.add(cacheKey(missingId));

        assertThrows(BusinessException.class, () -> queryService.getById(missingId));

        Long ttl = redisTemplate.getExpire(cacheKey(missingId), TimeUnit.SECONDS);

        assertNotNull(ttl);

        assertTrue(ttl > 0);

        assertTrue(ttl <= 30);

        System.out.println("NEGATIVE CACHE TTL: " + ttl + " seconds");
    }

// ========================================
// TC18 - NEGATIVE CACHE EXPIRATION
// ========================================

    @Test
    void shouldQueryDatabaseAgainAfterNegativeCacheExpires() throws Exception {

        UUID missingId = UUID.randomUUID();

        testKeys.add(cacheKey(missingId));

        statistics.clear();

        assertThrows(BusinessException.class, () -> queryService.getById(missingId));

        assertEquals(1L, sqlCount());

        assertTrue(cacheExists(missingId));

        // Shorten TTL so the test does not wait 30 seconds.

        assertEquals(Boolean.TRUE, redisTemplate.expire(cacheKey(missingId), Duration.ofMillis(200)));

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);

        while (cacheExists(missingId) && System.nanoTime() < deadline) {

            Thread.sleep(50);
        }

        assertFalse(cacheExists(missingId));

        statistics.clear();

        BusinessException ex = assertThrows(BusinessException.class, () -> queryService.getById(missingId));

        assertEquals(ErrorCode.PRODUCT_NOT_FOUND, ex.getErrorCode());

        // Expired negative cache requires a new DB read.

        assertEquals(1L, sqlCount());

        assertTrue(cacheExists(missingId));

        System.out.println("NEGATIVE CACHE EXPIRATION TEST PASSED");
    }

// ========================================
// TC19 - CONCURRENT NEGATIVE CACHE
// ========================================

    @Test
    void shouldPreventConcurrentMissingProductQueries() throws Exception {

        UUID missingId = UUID.randomUUID();

        testKeys.add(cacheKey(missingId));

        int requests = 1000;

        int threads = 50;

        assertFalse(cacheExists(missingId));

        statistics.clear();

        double durationMs = runCacheConcurrent(requests, threads, index -> {

            BusinessException ex = assertThrows(BusinessException.class, () -> queryService.getById(missingId));

            assertEquals(ErrorCode.PRODUCT_NOT_FOUND, ex.getErrorCode());
        });

        long queries = sqlCount();

        System.out.println("""
                
                ============================================
                   CONCURRENT NEGATIVE CACHE TEST
                ============================================
                Requests              : %d
                Threads               : %d
                Unique missing IDs    : 1
                Product not found     : %d
                SQL queries           : %d
                Redundant SQL queries : %d
                Duration              : %.2f ms
                Throughput            : %.2f req/s
                ============================================
                """.formatted(requests, threads, requests, queries, queries - 1, durationMs, requests * 1000.0 / durationMs));

        assertEquals(1L, queries);

        assertTrue(cacheExists(missingId));

        assertTrue(productCache.get(missingId).isNotFound());
    }

    // ========================================
    // TC20 - NEGATIVE CACHE INVALIDATION EVENT
    // ========================================

    /**
     * Verify that a stale negative cache entry
     * is evicted only after the transaction commits.
     */
    @Test
    void shouldEvictNegativeCacheAfterProductCreated() {

        // Arrange: Create an existing product.
        ProductResponse product = createProduct();

        // Simulate a stale negative cache entry.
        productCache.putNotFound(product.id());

        assertTrue(productCache.get(product.id()).isNotFound());

        // Act: Publish product changed event inside transaction.
        transactionTemplate.executeWithoutResult(status -> {

            eventPublisher.publishEvent(new ProductChangedEvent(product.id()));

            // Cache must remain until transaction commits.
            assertTrue(cacheExists(product.id()));
        });

        // Assert: AFTER_COMMIT listener must evict cache.
        assertFalse(cacheExists(product.id()));

        statistics.clear();

        // Reload product from PostgreSQL.
        ProductResponse response = queryService.getById(product.id());

        assertEquals(product.id(), response.id());

        // Database must be queried exactly once.
        assertEquals(1L, sqlCount());

        // Negative cache is replaced by positive cache.
        assertTrue(productCache.get(product.id()).isHit());

        System.out.println("NEGATIVE CACHE INVALIDATION TEST PASSED");
    }

    // ================================================
// TC21 - POSITIVE CACHE TTL DISTRIBUTION
// ================================================

    /**
     * Verify randomized TTLs using real Redis entries.
     * <p>
     * Reuse one product template and generate unique IDs
     * to avoid inserting hundreds of unnecessary
     * test products into PostgreSQL.
     * <p>
     * The objective is to test Redis cache expiration,
     * not database persistence.
     */
    @Test
    void shouldDistributePositiveCacheExpirationTimes() {

        ProductResponse template = createProduct();

        int samples = 300;

        List<Long> ttlValues = new ArrayList<>();

        // Group TTLs into 10-second buckets.
        Map<Long, Integer> distribution = new TreeMap<>();

        long startTime = System.nanoTime();

        for (int i = 0; i < samples; i++) {

            UUID id = UUID.randomUUID();

            String key = cacheKey(id);

            // Register key for cleanup after test.
            testKeys.add(key);

            // Synthetic DTO used only for cache testing.
            ProductResponse product = new ProductResponse(id, template.sku(), template.name(), template.description(), template.price(), template.status(), template.createdAt(), template.updatedAt());

            // Write product with randomized TTL.
            productCache.put(product);

            // Read remaining TTL directly from Redis.
            Long ttl = redisTemplate.getExpire(key, TimeUnit.MILLISECONDS);

            assertNotNull(ttl);

            // A successful write must have an expiration.
            assertTrue(ttl > 0);

            assertTrue(ttl <= 360_000, "TTL must not exceed 360 seconds");

            // Store remaining TTL in seconds.
            long ttlSeconds = ttl / 1000;

            ttlValues.add(ttlSeconds);

            // Calculate distribution bucket.
            long bucket = (ttlSeconds / 10) * 10;

            distribution.merge(bucket, 1, Integer::sum);
        }

        double durationMs = (System.nanoTime() - startTime) / 1_000_000.0;

        long minTtl = ttlValues.stream().mapToLong(Long::longValue).min().orElseThrow();

        long maxTtl = ttlValues.stream().mapToLong(Long::longValue).max().orElseThrow();

        double averageTtl = ttlValues.stream().mapToLong(Long::longValue).average().orElseThrow();

        long distinctTtls = ttlValues.stream().distinct().count();

        int peakBucket = distribution.values().stream().mapToInt(Integer::intValue).max().orElseThrow();

        System.out.println("""
                
                ============================================
                    REDIS TTL JITTER INTEGRATION TEST
                ============================================
                Cache entries       : %d
                Base TTL            : 300 seconds
                Maximum jitter      : 60 seconds
                Minimum observed TTL: %d seconds
                Maximum observed TTL: %d seconds
                Average TTL         : %.2f seconds
                Distinct TTL values : %d
                Peak 10s TTL bucket : %d entries
                Duration            : %.2f ms
                
                TTL DISTRIBUTION
                --------------------------------------------
                """.formatted(samples, minTtl, maxTtl, averageTtl, distinctTtls, peakBucket, durationMs));

        distribution.forEach((bucket, count) -> System.out.printf("%d - %d seconds : %3d entries %s%n", bucket, bucket + 9, count, "#".repeat(count)));

        System.out.println("============================================");

        assertEquals(samples, ttlValues.size());

        // Do not assert exact random frequencies.
        // Unit tests verify the configured TTL bounds.
    }

// ================================================
// TC22 - NEGATIVE CACHE TTL WITHOUT JITTER
// ================================================

    /**
     * Verify that positive cache jitter does not affect
     * negative cache expiration in real Redis.
     */
    @Test
    void shouldKeepNegativeCacheTtlUnchangedWhenJitterEnabled() {

        int samples = 30;

        List<Long> ttlValues = new ArrayList<>();

        for (int i = 0; i < samples; i++) {

            UUID missingId = UUID.randomUUID();

            String key = cacheKey(missingId);

            testKeys.add(key);

            // Populate negative cache directly.
            productCache.putNotFound(missingId);

            assertTrue(productCache.get(missingId).isNotFound());

            Long ttl = redisTemplate.getExpire(key, TimeUnit.MILLISECONDS);

            assertNotNull(ttl);

            assertTrue(ttl > 0);

            // Negative TTL must never include
            // the positive cache jitter.
            assertTrue(ttl <= 30_000, "Negative TTL must not exceed 30 seconds");

            ttlValues.add(ttl);
        }

        long minTtl = ttlValues.stream().mapToLong(Long::longValue).min().orElseThrow();

        long maxTtl = ttlValues.stream().mapToLong(Long::longValue).max().orElseThrow();

        System.out.println("""
                
                ============================================
                    NEGATIVE CACHE TTL ISOLATION TEST
                ============================================
                Samples             : %d
                Configured TTL      : 30000 ms
                Positive jitter     : 60000 ms
                Minimum observed TTL: %d ms
                Maximum observed TTL: %d ms
                ============================================
                """.formatted(samples, minTtl, maxTtl));

        assertEquals(samples, ttlValues.size());
    }
}