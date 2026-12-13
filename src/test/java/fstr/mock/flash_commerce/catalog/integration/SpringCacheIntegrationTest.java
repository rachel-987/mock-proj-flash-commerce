
package fstr.mock.flash_commerce.catalog.integration;

import fstr.mock.flash_commerce.catalog.dto.CreateProductRequest;
import fstr.mock.flash_commerce.catalog.dto.ProductResponse;
import fstr.mock.flash_commerce.catalog.service.ProductService;

import fstr.mock.flash_commerce.shared.exception.BusinessException;
import fstr.mock.flash_commerce.shared.exception.ErrorCode;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.data.redis.cache.RedisCacheWriter;

import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.cache.annotation.CachePut;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.EnableCaching;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import org.springframework.data.redis.serializer.JacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
        "app.scheduling.enabled=false",
        "spring.jpa.show-sql=false",
        "logging.level.org.hibernate.SQL=OFF"
})
@Import(SpringCacheIntegrationTest.CacheTestConfig.class)
class SpringCacheIntegrationTest {

    private static final String CACHE_NAME =
            "lab-products";

    private static final String PREFIX =
            "fc:lab:spring-cache:";

    @Autowired
    private ProductService productService;

    @Autowired
    private DemoProductCacheService demoService;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private CacheManager labCacheManager;

    private final List<String> testKeys =
            new ArrayList<>();

    // ========================================
    // TEST CONFIGURATION
    // ========================================

    @TestConfiguration
    @EnableCaching
    static class CacheTestConfig {

        @Bean
        CacheManager labCacheManager(
                RedisConnectionFactory connectionFactory
        ) {

            JacksonJsonRedisSerializer<ProductResponse>
                    serializer =
                    new JacksonJsonRedisSerializer<>(
                            ProductResponse.class
                    );

            RedisCacheConfiguration config =
                    RedisCacheConfiguration
                            .defaultCacheConfig()

                            .entryTtl(
                                    Duration.ofMinutes(5)
                            )

                            .disableCachingNullValues()

                            .computePrefixWith(
                                    cacheName ->
                                            PREFIX
                                                    + cacheName
                                                    + ":"
                            )

                            .serializeValuesWith(
                                    RedisSerializationContext
                                            .SerializationPair
                                            .fromSerializer(
                                                    serializer
                                            )
                            );

            RedisCacheWriter cacheWriter = RedisCacheWriter.create(
                    connectionFactory,
                    writer -> writer.immediateWrites()
            );

            return RedisCacheManager
                    .builder(cacheWriter)
                    .cacheDefaults(config)
                    .build();
        }

        @Bean
        DemoProductCacheService demoProductCacheService(
                ProductService productService
        ) {

            return new DemoProductCacheService(
                    productService
            );
        }
    }

    // ========================================
    // DEMO SERVICE
    // ========================================

    static class DemoProductCacheService {

        private final ProductService productService;

        // AtomicInteger: đếm số lần target method thực sự được thực thi.
        private final AtomicInteger executions =
                new AtomicInteger();

        DemoProductCacheService(
                ProductService productService
        ) {

            this.productService = productService;
        }

        @Cacheable(
                cacheNames = CACHE_NAME,
                cacheManager = "labCacheManager",
                key = "#p0.toString()"
        )
        public ProductResponse getById(UUID id) {

            executions.incrementAndGet();

            return productService.getById(id);
        }

        @CachePut(
                cacheNames = CACHE_NAME,
                cacheManager = "labCacheManager",
                key = "#p0.toString()"
        )
        public ProductResponse refresh(UUID id) {

            executions.incrementAndGet();

            return productService.getById(id);
        }

        @CacheEvict(
                cacheNames = CACHE_NAME,
                cacheManager = "labCacheManager",
                key = "#p0.toString()"
        )
        public void evict(UUID id) {
        }

        public ProductResponse internalCall(UUID id) {

            // Self-invocation: bypass Spring Proxy
            return this.getById(id);
        }

        public int executionCount() {

            return executions.get();
        }

        public void resetCounter() {

            executions.set(0);
        }
    }

    // ========================================
    // SETUP & CLEANUP
    // ========================================

    @BeforeEach
    void setUp() {

        demoService.resetCounter();
    }

    @AfterEach
    void cleanUp() {

        if (!testKeys.isEmpty()) {
            redisTemplate.delete(testKeys);
        }
    }

    private ProductResponse createProduct() {

        ProductResponse product =
                productService.create(
                        new CreateProductRequest(
                                "TEST-" + UUID.randomUUID(),
                                "Samsung Galaxy S24",
                                "Spring Cache test",
                                new BigDecimal("18000000")
                        )
                );

        testKeys.add(cacheKey(product.id()));

        return product;
    }

    private String cacheKey(UUID id) {

        return PREFIX + CACHE_NAME + ":" + id;
    }

    private boolean cacheExists(UUID id) {

        return Boolean.TRUE.equals(
                redisTemplate.hasKey(cacheKey(id))
        );
    }

    // ========================================
    // TC01 - CACHEABLE
    // ========================================

    @Test
    void shouldPopulateRedisUsingCacheable() {

        ProductResponse product = createProduct();

        assertFalse(cacheExists(product.id()));

        ProductResponse response =
                demoService.getById(product.id());

        assertEquals(product.id(), response.id());

        assertEquals(
                1,
                demoService.executionCount()
        );

        assertTrue(cacheExists(product.id()));

        String json = redisTemplate
                .opsForValue()
                .get(cacheKey(product.id()));

        assertNotNull(json);

        assertTrue(json.contains("Samsung Galaxy S24"));

        System.out.println(
                "SPRING CACHE JSON: " + json
        );
    }

    // ========================================
    // TC02 - CACHE HIT
    // ========================================

    @Test
    void shouldSkipTargetMethodOnCacheHit() {

        ProductResponse product = createProduct();

        ProductResponse first =
                demoService.getById(product.id());

        for (int i = 0; i < 100; i++) {

            ProductResponse response =
                    demoService.getById(product.id());

            assertEquals(first, response);
        }

        assertEquals(
                1,
                demoService.executionCount()
        );

        System.out.println("""
                
                ========================================
                    SPRING CACHEABLE TEST
                ========================================
                Total calls      : 101
                Method executions: %d
                Cache hits       : 100
                Cache misses     : 1
                ========================================
                """.formatted(
                demoService.executionCount()
        ));
    }

    // ========================================
    // TC03 - CACHE PUT
    // ========================================

    @Test
    void shouldAlwaysExecuteMethodUsingCachePut() {

        ProductResponse product = createProduct();

        demoService.getById(product.id());

        demoService.refresh(product.id());

        demoService.refresh(product.id());

        assertEquals(
                3,
                demoService.executionCount()
        );

        assertTrue(cacheExists(product.id()));
    }

    // ========================================
    // TC04 - CACHE EVICT
    // ========================================

    @Test
    void shouldRemoveCacheUsingCacheEvict() {

        ProductResponse product = createProduct();

        demoService.getById(product.id());

        assertTrue(cacheExists(product.id()));

        demoService.evict(product.id());

        assertFalse(cacheExists(product.id()));

        demoService.getById(product.id());

        assertEquals(
                2,
                demoService.executionCount()
        );

        assertTrue(cacheExists(product.id()));
    }

    // ========================================
    // TC05 - SELF INVOCATION
    // ========================================

    @Test
    void shouldBypassCacheOnSelfInvocation() {

        ProductResponse product = createProduct();

        for (int i = 0; i < 100; i++) {

            demoService.internalCall(
                    product.id()
            );
        }

        assertEquals(
                100,
                demoService.executionCount()
        );

        assertFalse(cacheExists(product.id()));

        System.out.println("""
                
                ========================================
                    SELF INVOCATION TEST
                ========================================
                Total calls      : 100
                Method executions: %d
                Cache populated  : %s
                ========================================
                """.formatted(
                demoService.executionCount(),
                cacheExists(product.id())
        ));
    }

    // ========================================
    // TC06 - EXTERNAL INVOCATION
    // ========================================

    @Test
    void shouldInterceptExternalMethodInvocation() {

        ProductResponse product = createProduct();

        assertTrue(AopUtils.isAopProxy(demoService));

        for (int i = 0; i < 100; i++) {

            demoService.getById(
                    product.id()
            );
        }

        assertEquals(
                1,
                demoService.executionCount()
        );

        assertTrue(cacheExists(product.id()));

        System.out.println("""
                
                ========================================
                    EXTERNAL INVOCATION TEST
                ========================================
                Is AOP Proxy     : %s
                Proxy class      : %s
                Total calls      : 100
                Method executions: %d
                ========================================
                """.formatted(
                AopUtils.isAopProxy(demoService),
                demoService.getClass().getName(),
                demoService.executionCount()
        ));
    }

    // ========================================
    // TC07 - EXCEPTION
    // ========================================

    @Test
    void shouldNotPopulateCacheWhenMethodThrowsException() {

        UUID missingId = UUID.randomUUID();

        testKeys.add(cacheKey(missingId));

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> demoService.getById(missingId)
        );

        assertEquals(
                ErrorCode.PRODUCT_NOT_FOUND,
                ex.getErrorCode()
        );

        assertFalse(cacheExists(missingId));

        assertEquals(
                1,
                demoService.executionCount()
        );
    }

    // ========================================
    // TC08 - CACHE TTL
    // ========================================

    @Test
    void shouldConfigureRedisCacheTtl() {

        ProductResponse product = createProduct();

        demoService.getById(product.id());

        Long ttl = redisTemplate.getExpire(
                cacheKey(product.id()),
                TimeUnit.SECONDS
        );

        assertNotNull(ttl);
        assertTrue(ttl > 0);
        assertTrue(ttl <= 300);

        assertNotNull(
                labCacheManager.getCache(CACHE_NAME)
        );

        System.out.println(
                "SPRING CACHE TTL: "
                        + ttl
                        + " seconds"
        );
    }
}
