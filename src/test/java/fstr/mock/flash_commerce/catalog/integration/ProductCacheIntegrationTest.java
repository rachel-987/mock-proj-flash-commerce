package fstr.mock.flash_commerce.catalog.integration;

import fstr.mock.flash_commerce.catalog.cache.ProductCache;
import fstr.mock.flash_commerce.catalog.dto.CreateProductRequest;
import fstr.mock.flash_commerce.catalog.dto.UpdateProductRequest;
import fstr.mock.flash_commerce.catalog.dto.ProductResponse;
import fstr.mock.flash_commerce.catalog.model.Product;
import fstr.mock.flash_commerce.catalog.service.ProductService;
import fstr.mock.flash_commerce.catalog.service.ProductQueryService;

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
import org.springframework.data.redis.core.StringRedisTemplate;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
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
        "logging.level.fstr.mock.flash_commerce.catalog.cache=INFO"
})
class ProductCacheIntegrationTest {

    private static final BigDecimal ORIGINAL_PRICE =
            new BigDecimal("18000000");

    private static final BigDecimal UPDATED_PRICE =
            new BigDecimal("17000000");

    private static final String CACHE_PREFIX =
            "fc:catalog:product:v1:";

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

    private final List<String> testKeys =
            new ArrayList<>();

    // ========================================
    // SETUP & CLEANUP
    // ========================================

    @BeforeEach
    void setUp() {

        statistics = entityManagerFactory
                .unwrap(SessionFactory.class)
                .getStatistics();

        assertTrue(statistics.isStatisticsEnabled());

        statistics.clear();

        transactionTemplate =
                new TransactionTemplate(transactionManager);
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

        ProductResponse product = productService.create(
                new CreateProductRequest(
                        "TEST-" + UUID.randomUUID(),
                        "Samsung Galaxy S24",
                        "Product cache integration test",
                        ORIGINAL_PRICE
                )
        );

        testKeys.add(cacheKey(product.id()));

        return product;
    }

    private UpdateProductRequest updateRequest() {

        return new UpdateProductRequest(
                "Samsung Galaxy S24 Updated",
                "Updated description",
                UPDATED_PRICE
        );
    }

    private String cacheKey(UUID productId) {

        return CACHE_PREFIX + productId;
    }

    private boolean cacheExists(UUID productId) {

        return Boolean.TRUE.equals(
                redisTemplate.hasKey(
                        cacheKey(productId)
                )
        );
    }

    private ProductResponse getCachedProduct(UUID productId) {

        String json = redisTemplate
                .opsForValue()
                .get(cacheKey(productId));

        assertNotNull(json, "Product cache does not exist");

        return jsonMapper.readValue(
                json,
                ProductResponse.class
        );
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

        ProductResponse response =
                queryService.getById(product.id());

        long queries = sqlCount();

        assertEquals(product.id(), response.id());

        assertEquals(
                ORIGINAL_PRICE,
                response.price()
        );

        assertEquals(1L, queries);

        assertTrue(cacheExists(product.id()));

        assertEquals(
                response,
                getCachedProduct(product.id())
        );
    }

    // ========================================
    // TC02 - CACHE HIT
    // ========================================

    @Test
    void shouldReturnCachedProductWithoutSqlQuery() {

        ProductResponse product = createProduct();

        // First request: Cache Miss
        ProductResponse first =
                queryService.getById(product.id());

        assertTrue(cacheExists(product.id()));

        statistics.clear();

        // Second request: Cache Hit
        ProductResponse second =
                queryService.getById(product.id());

        long queries = sqlCount();

        assertEquals(first, second);

        assertEquals(
                0L,
                queries,
                "Cache Hit should not execute SQL"
        );

        System.out.println(
                "CACHE HIT SQL COUNT: " + queries
        );
    }

    // ========================================
    // TC03 - CACHE TTL
    // ========================================

    @Test
    void shouldPopulateCacheWithCorrectTtl() {

        ProductResponse product = createProduct();

        queryService.getById(product.id());

        Long ttl = redisTemplate.getExpire(
                cacheKey(product.id()),
                TimeUnit.SECONDS
        );

        assertNotNull(ttl);

        assertTrue(ttl > 0);

        assertTrue(ttl <= 300);

        System.out.println(
                "PRODUCT CACHE TTL: " + ttl + " seconds"
        );
    }

    // ========================================
    // TC04 - UPDATE INVALIDATION
    // ========================================

    @Test
    void shouldInvalidateCacheAfterProductUpdate() {

        ProductResponse product = createProduct();

        queryService.getById(product.id());

        assertTrue(cacheExists(product.id()));

        assertEquals(
                ORIGINAL_PRICE,
                getCachedProduct(product.id()).price()
        );

        productService.update(
                product.id(),
                updateRequest()
        );

        // Transaction committed, listener evicted cache.
        assertFalse(cacheExists(product.id()));

        statistics.clear();

        ProductResponse updated =
                queryService.getById(product.id());

        long queries = sqlCount();

        assertEquals(
                UPDATED_PRICE,
                updated.price()
        );

        assertEquals(
                "Samsung Galaxy S24 Updated",
                updated.name()
        );

        assertEquals(1L, queries);

        assertEquals(
                UPDATED_PRICE,
                getCachedProduct(product.id()).price()
        );
    }

    // ========================================
    // TC05 - DEACTIVATE INVALIDATION
    // ========================================

    @Test
    void shouldInvalidateCacheAfterProductDeactivation() {

        ProductResponse product = createProduct();

        queryService.getById(product.id());

        assertEquals(
                Product.Status.ACTIVE,
                getCachedProduct(product.id()).status()
        );

        productService.deactivate(product.id());

        assertFalse(cacheExists(product.id()));

        ProductResponse response =
                queryService.getById(product.id());

        assertEquals(
                Product.Status.INACTIVE,
                response.status()
        );

        assertEquals(
                Product.Status.INACTIVE,
                getCachedProduct(product.id()).status()
        );
    }

    // ========================================
    // TC06 - ACTIVATE INVALIDATION
    // ========================================

    @Test
    void shouldInvalidateCacheAfterProductActivation() {

        ProductResponse product = createProduct();

        productService.deactivate(product.id());

        queryService.getById(product.id());

        assertEquals(
                Product.Status.INACTIVE,
                getCachedProduct(product.id()).status()
        );

        productService.activate(product.id());

        assertFalse(cacheExists(product.id()));

        ProductResponse response =
                queryService.getById(product.id());

        assertEquals(
                Product.Status.ACTIVE,
                response.status()
        );

        assertEquals(
                Product.Status.ACTIVE,
                getCachedProduct(product.id()).status()
        );
    }

    // ========================================
    // TC07 - TRANSACTION ROLLBACK
    // ========================================

    @Test
    void shouldKeepCacheWhenProductUpdateRolledBack() {

        ProductResponse product = createProduct();

        ProductResponse original =
                queryService.getById(product.id());

        assertTrue(cacheExists(product.id()));

        transactionTemplate.executeWithoutResult(status -> {

            productService.update(
                    product.id(),
                    updateRequest()
            );

            // DB update chưa commit.
            // Cache cũ vẫn phải tồn tại.
            assertTrue(cacheExists(product.id()));

            assertEquals(
                    ORIGINAL_PRICE,
                    getCachedProduct(product.id()).price()
            );

            // Cố tình rollback toàn bộ transaction.
            status.setRollbackOnly();
        });

        // AFTER_COMMIT listener không được thực thi.
        assertTrue(cacheExists(product.id()));

        ProductResponse cached =
                getCachedProduct(product.id());

        assertEquals(original, cached);

        ProductResponse fromDatabase =
                productService.getById(product.id());

        assertEquals(
                ORIGINAL_PRICE,
                fromDatabase.price()
        );

        assertEquals(
                "Samsung Galaxy S24",
                fromDatabase.name()
        );

        System.out.println(
                "CACHE ROLLBACK TEST PASSED"
        );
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

            productService.update(
                    product.id(),
                    updateRequest()
            );

            // ProductService.update() đã return
            // nhưng outer transaction chưa commit.

            assertTrue(
                    cacheExists(product.id()),
                    "Cache must not be evicted before commit"
            );

            assertEquals(
                    ORIGINAL_PRICE,
                    getCachedProduct(product.id()).price()
            );
        });

        // Outer transaction đã commit.
        assertFalse(
                cacheExists(product.id()),
                "Cache must be evicted after commit"
        );

        ProductResponse updated =
                queryService.getById(product.id());

        assertEquals(
                UPDATED_PRICE,
                updated.price()
        );

        System.out.println(
                "AFTER COMMIT INVALIDATION TEST PASSED"
        );
    }

    // ========================================
    // TC09 - PRODUCT NOT FOUND
    // ========================================

    @Test
    void shouldNotCacheNonExistentProduct() {

        UUID productId = UUID.randomUUID();

        testKeys.add(cacheKey(productId));

        statistics.clear();

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> queryService.getById(productId)
        );

        assertEquals(
                ErrorCode.PRODUCT_NOT_FOUND,
                ex.getErrorCode()
        );

        assertEquals(1L, sqlCount());

        assertFalse(cacheExists(productId));
    }

    // ========================================
    // TC10 - INVALID CACHED JSON
    // ========================================

    @Test
    void shouldFallbackToDatabaseWhenCachedJsonIsInvalid() {

        ProductResponse product = createProduct();

        // Cố tình ghi JSON lỗi vào Redis.
        redisTemplate.opsForValue().set(
                cacheKey(product.id()),
                "INVALID_JSON",
                Duration.ofMinutes(5)
        );

        statistics.clear();

        ProductResponse response =
                queryService.getById(product.id());

        long queries = sqlCount();

        assertEquals(product.id(), response.id());

        assertEquals(
                ORIGINAL_PRICE,
                response.price()
        );

        assertEquals(1L, queries);

        // Cache lỗi phải được thay thế bằng JSON hợp lệ.
        assertEquals(
                response,
                getCachedProduct(product.id())
        );
    }

    // ========================================
    // TC11 - BUSINESS READ BYPASSES CACHE
    // ========================================

    @Test
    void shouldReadLatestDatabaseStateForBusinessOperations() {

        ProductResponse product = createProduct();

        ProductResponse fromDatabase =
                productService.getById(product.id());

        // Cố tình tạo cache có giá và trạng thái cũ/sai.
        ProductResponse staleProduct = new ProductResponse(
                fromDatabase.id(),
                fromDatabase.sku(),
                fromDatabase.name(),
                fromDatabase.description(),
                new BigDecimal("1000000"),
                Product.Status.INACTIVE,
                fromDatabase.createdAt(),
                fromDatabase.updatedAt()
        );

        productCache.put(staleProduct);

        statistics.clear();

        ProductResponse cachedResponse =
                queryService.getById(product.id());

        assertEquals(
                new BigDecimal("1000000"),
                cachedResponse.price()
        );

        assertEquals(
                Product.Status.INACTIVE,
                cachedResponse.status()
        );

        assertEquals(0L, sqlCount());

        // Business read phải bỏ qua Redis.
        statistics.clear();

        ProductResponse businessResponse =
                productService.getById(product.id());

        assertEquals(
                ORIGINAL_PRICE,
                businessResponse.price()
        );

        assertEquals(
                Product.Status.ACTIVE,
                businessResponse.status()
        );

        assertEquals(1L, sqlCount());

        System.out.println(
                "BUSINESS READ BYPASS CACHE TEST PASSED"
        );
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

        ProductResponse expected =
                productService.getById(productId);

        // ------------------------------------
        // WITHOUT CACHE
        // ------------------------------------

        productCache.evict(productId);

        assertFalse(cacheExists(productId));

        BenchmarkResult withoutCache = benchmark(
                requests,
                expected,
                () -> productService.getById(productId)
        );

        // ------------------------------------
        // WITH CACHE - COLD START
        // ------------------------------------

        productCache.evict(productId);

        assertFalse(cacheExists(productId));

        BenchmarkResult withCache = benchmark(
                requests,
                expected,
                () -> queryService.getById(productId)
        );

        // ------------------------------------
        // WITH CACHE - WARM START
        // ------------------------------------

        assertTrue(cacheExists(productId));

        BenchmarkResult warmCache = benchmark(
                requests,
                expected,
                () -> queryService.getById(productId)
        );

        // ------------------------------------
        // CALCULATE METRICS
        // ------------------------------------

        long savedQueries =
                withoutCache.sqlQueries()
                        - withCache.sqlQueries();

        double queryReduction =
                savedQueries * 100.0
                        / withoutCache.sqlQueries();

        // Trong workload này, mỗi Cache Miss
        // thực hiện đúng một SQL statement.
        double hitRate =
                (requests - withCache.sqlQueries())
                        * 100.0 / requests;

        double speedup =
                withoutCache.durationMs()
                        / withCache.durationMs();

        double warmSpeedup =
                withoutCache.durationMs()
                        / warmCache.durationMs();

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
                """.formatted(
                requests,
                warmupRequests,

                withoutCache.sqlQueries(),
                withoutCache.durationMs(),
                withoutCache.averageLatency(),
                withoutCache.throughput(),

                withCache.sqlQueries(),
                withCache.durationMs(),
                withCache.averageLatency(),
                withCache.throughput(),

                warmCache.sqlQueries(),
                warmCache.durationMs(),
                warmCache.averageLatency(),
                warmCache.throughput(),

                savedQueries,
                queryReduction,
                hitRate,
                speedup,
                warmSpeedup
        ));

        // ------------------------------------
        // ASSERT CORRECTNESS
        // ------------------------------------

        assertAll(

                () -> assertEquals(
                        1000L,
                        withoutCache.sqlQueries()
                ),

                () -> assertEquals(
                        1L,
                        withCache.sqlQueries()
                ),

                () -> assertEquals(
                        0L,
                        warmCache.sqlQueries()
                ),

                () -> assertTrue(
                        cacheExists(productId)
                )
        );
    }

    // ========================================
    // BENCHMARK HELPER
    // ========================================

    private BenchmarkResult benchmark(
            int requests,
            ProductResponse expected,
            Supplier<ProductResponse> action
    ) {

        statistics.clear();

        long startTime = System.nanoTime();

        for (int i = 0; i < requests; i++) {

            ProductResponse response =
                    action.get();

            assertEquals(expected, response);
        }

        long elapsedNanos =
                System.nanoTime() - startTime;

        double durationMs =
                elapsedNanos / 1_000_000.0;

        return new BenchmarkResult(
                requests,
                sqlCount(),
                durationMs
        );
    }

    private record BenchmarkResult(
            int requests,
            long sqlQueries,
            double durationMs
    ) {

        double averageLatency() {

            return durationMs / requests;
        }

        double throughput() {

            return requests * 1000.0 / durationMs;
        }
    }
}