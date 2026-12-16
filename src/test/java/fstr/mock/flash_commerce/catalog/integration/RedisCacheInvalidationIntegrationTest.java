package fstr.mock.flash_commerce.catalog.integration;

import fstr.mock.flash_commerce.catalog.infrastructure.cache.CaffeineProductCacheAdapter;
import fstr.mock.flash_commerce.catalog.application.port.out.ProductCache;
import fstr.mock.flash_commerce.catalog.infrastructure.cache.RedisProductCacheAdapter;
import fstr.mock.flash_commerce.catalog.infrastructure.cache.RedisCacheInvalidationPublisher;
import fstr.mock.flash_commerce.catalog.infrastructure.cache.RedisCacheInvalidationSubscriber;

import fstr.mock.flash_commerce.catalog.application.dto.CreateProductRequest;
import fstr.mock.flash_commerce.catalog.application.dto.ProductResponse;
import fstr.mock.flash_commerce.catalog.application.dto.UpdateProductRequest;

import fstr.mock.flash_commerce.catalog.application.service.ProductService;
import fstr.mock.flash_commerce.catalog.application.service.ProductQueryService;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Integration tests for real Redis Pub/Sub
 * and distributed local cache invalidation.
 * <p>
 * Uses:
 * - Real PostgreSQL.
 * - Real Redis.
 * - Real Caffeine.
 * - Independent local cache instances.
 * <p>
 * Tests do not run inside a test-level transaction.
 */
@SpringBootTest(properties = {"app.scheduling.enabled=false",

        "app.cache.product.local.enabled=true",

        "app.cache.product.local.maximum-size=10000",

        "app.cache.product.local.ttl=30s",

        "app.cache.product.local.negative-ttl=5s",

        "app.cache.product.invalidation.enabled=true",

        "app.cache.product.invalidation.channel=fc:lab:product:invalidation:v1",

        "spring.jpa.show-sql=false",

        "logging.level.org.hibernate.SQL=OFF",

        "logging.level.fstr.mock.flash_commerce.catalog.infrastructure.cache=INFO"})
class RedisCacheInvalidationIntegrationTest {

    private static final String CHANNEL = "fc:lab:product:invalidation:v1";

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    @Autowired
    private ProductService productService;

    @Autowired
    private ProductQueryService queryService;

    @Autowired
    private ProductCache productCache;

    @Autowired
    private CaffeineProductCacheAdapter localCache;

    @Autowired
    private RedisProductCacheAdapter redisCache;

    @Autowired
    private RedisCacheInvalidationPublisher publisher;

    @Autowired
    private RedisConnectionFactory connectionFactory;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private TransactionTemplate transactionTemplate;

    private final List<UUID> testProductIds = new ArrayList<>();

    private final List<RedisMessageListenerContainer> testContainers = new ArrayList<>();

    // ================================================
    // TEST SETUP AND CLEANUP
    // ================================================

    @BeforeEach
    void setUp() {

        transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @AfterEach
    void tearDown() throws Exception {

        // Close additional subscriber connections.
        for (RedisMessageListenerContainer container : testContainers) {

            container.destroy();
        }

        testContainers.clear();

        // Delete only cache entries belonging
        // to the current test.
        for (UUID productId : testProductIds) {

            productCache.evict(productId);
        }

        testProductIds.clear();
    }

    /**
     * Create and reload a persisted product.
     * <p>
     * Reloading avoids timestamp precision mismatch
     * between Java Instant and PostgreSQL.
     */
    private ProductResponse createProduct() {

        ProductResponse created = productService.create(new CreateProductRequest("TEST-" + UUID.randomUUID(), "Samsung Galaxy S24", "Redis Pub/Sub integration test", new BigDecimal("18000000")));

        testProductIds.add(created.id());

        return productService.getById(created.id());
    }

    private UpdateProductRequest updateRequest() {

        return new UpdateProductRequest("Samsung Galaxy S24 Updated", "Updated product description", new BigDecimal("17000000"));
    }

    /**
     * Create an independent local cache.
     * <p>
     * Simulates another application's JVM-local cache.
     */
    private CaffeineProductCacheAdapter createRemoteCache() {

        return new CaffeineProductCacheAdapter(1000, Duration.ofSeconds(30), Duration.ofSeconds(5));
    }

    /**
     * Start an independent Redis subscription.
     * <p>
     * Unlike Spring-managed beans, manually created
     * containers require explicit lifecycle management.
     */
    private RedisMessageListenerContainer startSubscriber(MessageListener listener) {

        RedisMessageListenerContainer container = new RedisMessageListenerContainer();

        container.setConnectionFactory(connectionFactory);

        container.addMessageListener(listener, new ChannelTopic(CHANNEL));

        container.afterPropertiesSet();

        // Register before starting so cleanup can
        // still run if startup fails.
        testContainers.add(container);

        container.start();

        assertTrue(container.isRunning(), "Redis subscriber did not start");

        return container;
    }

    /**
     * Start a real Redis subscriber that invalidates
     * an independent Caffeine cache.
     */
    private RedisMessageListenerContainer startRemoteCache(CaffeineProductCacheAdapter cache) {

        return startSubscriber(new RedisCacheInvalidationSubscriber(cache));
    }

    /**
     * Wait for an asynchronous condition.
     * <p>
     * Avoid using one fixed Thread.sleep() duration
     * as proof of successful message delivery.
     */
    private void awaitCondition(BooleanSupplier condition, Duration timeout) throws InterruptedException {

        long deadline = System.nanoTime() + timeout.toNanos();

        while (System.nanoTime() < deadline) {

            if (condition.getAsBoolean()) {

                return;
            }

            Thread.sleep(10);
        }

        assertTrue(condition.getAsBoolean(), "Condition was not satisfied before timeout");
    }

    // ================================================
    // GROUP 1: BASIC PUB/SUB INVALIDATION
    // ================================================

    /**
     * TC01 - Verify the actual Spring-managed
     * subscriber receives Redis messages.
     */
    @Test
    void shouldInvalidateLocalCacheWhenMessageIsPublished() throws InterruptedException {

        ProductResponse product = createProduct();

        UUID id = product.id();

        // Prepare L1 and L2.
        productCache.put(product);

        assertTrue(localCache.get(id).isHit());

        assertTrue(redisCache.get(id).isHit());

        // Publish through the actual production publisher.
        publisher.publish(id);

        // Subscriber processing is asynchronous.
        awaitCondition(() -> localCache.get(id).isMiss(), TIMEOUT);

        // Subscriber must not delete Redis L2.
        assertTrue(redisCache.get(id).isHit());

        System.out.println("REDIS PUB/SUB LOCAL INVALIDATION TEST PASSED");
    }

    /**
     * TC02 - One Redis message must invalidate
     * three independent local caches.
     */
    @Test
    void shouldBroadcastInvalidationToMultipleLocalCaches() throws InterruptedException {

        ProductResponse product = createProduct();

        UUID id = product.id();

        CaffeineProductCacheAdapter remoteB = createRemoteCache();

        CaffeineProductCacheAdapter remoteC = createRemoteCache();

        // Start actual Redis subscriptions.
        startRemoteCache(remoteB);

        startRemoteCache(remoteC);

        productCache.put(product);

        remoteB.put(product);

        remoteC.put(product);

        assertTrue(localCache.get(id).isHit());

        assertTrue(remoteB.get(id).isHit());

        assertTrue(remoteC.get(id).isHit());

        long start = System.nanoTime();

        // Broadcast to all subscribers.
        publisher.publish(id);

        awaitCondition(() -> localCache.get(id).isMiss() && remoteB.get(id).isMiss() && remoteC.get(id).isMiss(), TIMEOUT);

        double durationMs = (System.nanoTime() - start) / 1_000_000.0;

        // Redis L2 must not be invalidated by subscribers.
        assertTrue(redisCache.get(id).isHit());

        System.out.println("""
                
                ============================================
                    MULTI-INSTANCE INVALIDATION TEST
                ============================================
                Published messages  : 1
                Local cache instances: 3
                Invalidated caches  : 3
                Redis L2 preserved  : true
                Observed duration   : %.2f ms
                ============================================
                """.formatted(durationMs));
    }

    // ================================================
    // GROUP 2: TRANSACTIONAL INVALIDATION
    // ================================================

    /**
     * TC03 - Updating a product must invalidate
     * Redis and all subscribed local caches.
     */
    @Test
    void shouldInvalidateRemoteCacheAfterProductUpdate() throws InterruptedException {

        ProductResponse original = createProduct();

        UUID id = original.id();

        CaffeineProductCacheAdapter remoteCache = createRemoteCache();

        startRemoteCache(remoteCache);

        // Both simulated application instances
        // currently cache the old product.
        queryService.getById(id);

        remoteCache.put(original);

        assertTrue(localCache.get(id).isHit());

        assertTrue(remoteCache.get(id).isHit());

        assertTrue(redisCache.get(id).isHit());

        // Commit update through the actual service.
        productService.update(id, updateRequest());

        // Publisher should broadcast invalidation
        // only after transaction commit.
        awaitCondition(() -> remoteCache.get(id).isMiss(), TIMEOUT);

        assertTrue(localCache.get(id).isMiss());

        assertTrue(redisCache.get(id).isMiss());

        // Load the new persisted product.
        ProductResponse updated = queryService.getById(id);

        assertEquals(new BigDecimal("17000000"), updated.price());

        System.out.println("DISTRIBUTED AFTER COMMIT INVALIDATION PASSED");
    }

    /**
     * TC04 - No invalidation should occur before
     * the surrounding transaction commits.
     */
    @Test
    void shouldKeepRemoteCacheUntilTransactionCommits() throws InterruptedException {

        ProductResponse original = createProduct();

        UUID id = original.id();

        CaffeineProductCacheAdapter remoteCache = createRemoteCache();

        startRemoteCache(remoteCache);

        productCache.put(original);

        remoteCache.put(original);

        transactionTemplate.executeWithoutResult(status -> {

            productService.update(id, updateRequest());

            // Outer transaction is still active.
            assertTrue(localCache.get(id).isHit());

            assertTrue(remoteCache.get(id).isHit());

            assertTrue(redisCache.get(id).isHit());
        });

        // Outer transaction has now committed.
        awaitCondition(() -> remoteCache.get(id).isMiss(), TIMEOUT);

        assertTrue(localCache.get(id).isMiss());

        assertTrue(redisCache.get(id).isMiss());
    }

    /**
     * TC05 - Rolling back a product update must
     * not publish a distributed invalidation message.
     */
    @Test
    void shouldNotPublishInvalidationWhenUpdateRollsBack() throws InterruptedException {

        ProductResponse original = createProduct();

        UUID id = original.id();

        CaffeineProductCacheAdapter remoteCache = createRemoteCache();

        RedisCacheInvalidationSubscriber subscriber = new RedisCacheInvalidationSubscriber(remoteCache);

        CountDownLatch received = new CountDownLatch(1);

        startSubscriber((message, pattern) -> {

            subscriber.onMessage(message, pattern);

            String payload = new String(message.getBody(), java.nio.charset.StandardCharsets.UTF_8);

            if (id.toString().equals(payload)) {

                received.countDown();
            }
        });

        productCache.put(original);

        remoteCache.put(original);

        transactionTemplate.executeWithoutResult(status -> {

            productService.update(id, updateRequest());

            status.setRollbackOnly();
        });

        // Check that no matching invalidation arrives
        // during the bounded observation period.
        assertFalse(received.await(500, TimeUnit.MILLISECONDS));

        assertTrue(localCache.get(id).isHit());

        assertTrue(remoteCache.get(id).isHit());

        assertTrue(redisCache.get(id).isHit());

        ProductResponse persisted = productService.getById(id);

        assertEquals(original, persisted);

        System.out.println("DISTRIBUTED ROLLBACK TEST PASSED");
    }

    // ================================================
    // GROUP 3: NEGATIVE CACHE INVALIDATION
    // ================================================

    /**
     * TC06 - Invalidate negative cache entries
     * in multiple local caches.
     */
    @Test
    void shouldInvalidateRemoteNegativeCache() throws InterruptedException {

        UUID missingId = UUID.randomUUID();

        testProductIds.add(missingId);

        CaffeineProductCacheAdapter remoteCache = createRemoteCache();

        startRemoteCache(remoteCache);

        productCache.putNotFound(missingId);

        remoteCache.putNotFound(missingId);

        assertTrue(localCache.get(missingId).isNotFound());

        assertTrue(remoteCache.get(missingId).isNotFound());

        // Simulate cache invalidation for a resource
        // that may have changed or been created.
        publisher.publish(missingId);

        awaitCondition(() -> localCache.get(missingId).isMiss() && remoteCache.get(missingId).isMiss(), TIMEOUT);

        // L2 is preserved because this test only
        // exercises subscriber behavior.
        assertTrue(redisCache.get(missingId).isNotFound());
    }

    // ================================================
    // GROUP 4: MALFORMED MESSAGE HANDLING
    // ================================================

    /**
     * TC07 - A malformed message must not prevent
     * subsequent valid messages from being processed.
     */
    @Test
    void shouldContinueProcessingAfterMalformedMessage() throws InterruptedException {

        ProductResponse product = createProduct();

        UUID id = product.id();

        CaffeineProductCacheAdapter remoteCache = createRemoteCache();

        RedisCacheInvalidationSubscriber subscriber = new RedisCacheInvalidationSubscriber(remoteCache);

        CountDownLatch malformedProcessed = new CountDownLatch(1);

        startSubscriber((message, pattern) -> {

            subscriber.onMessage(message, pattern);

            String payload = new String(message.getBody(), java.nio.charset.StandardCharsets.UTF_8);

            if ("INVALID_UUID".equals(payload)) {

                malformedProcessed.countDown();
            }
        });

        remoteCache.put(product);

        redisTemplate.convertAndSend(CHANNEL, "INVALID_UUID");

        assertTrue(malformedProcessed.await(5, TimeUnit.SECONDS));

        assertTrue(remoteCache.get(id).isHit());

        // The next valid message must still work.
        publisher.publish(id);

        awaitCondition(() -> remoteCache.get(id).isMiss(), TIMEOUT);
    }

    // ================================================
    // GROUP 5: AT-MOST-ONCE DELIVERY
    // ================================================

    /**
     * TC08 - An offline subscriber does not receive
     * messages published during its disconnection.
     * <p>
     * Local TTL is the fallback mechanism for
     * this missed invalidation scenario.
     */
    @Test
    void shouldDemonstrateMessageLossForOfflineSubscriber() throws InterruptedException {

        ProductResponse original = createProduct();

        UUID id = original.id();

        // Short TTL for the test only.
        CaffeineProductCacheAdapter offlineCache = new CaffeineProductCacheAdapter(100, Duration.ofSeconds(3), Duration.ofSeconds(1));

        RedisMessageListenerContainer connection = startRemoteCache(offlineCache);

        // Simulate disconnected subscriber while
        // the application retains its local cache.
        connection.stop();

        offlineCache.put(original);

        assertTrue(offlineCache.get(id).isHit());

        // This commits and broadcasts an invalidation.
        // The disconnected subscriber misses it.
        productService.update(id, updateRequest());

        assertTrue(offlineCache.get(id).isHit());

        assertEquals(original.price(), offlineCache.get(id).product().price());

        // Reconnect. Redis Pub/Sub cannot replay
        // the previously published message.
        connection.start();

        assertTrue(connection.isRunning());

        assertTrue(offlineCache.get(id).isHit());

        // Local expiration eventually removes stale data.
        awaitCondition(() -> offlineCache.get(id).isMiss(), TIMEOUT);

        ProductResponse updated = productService.getById(id);

        assertEquals(new BigDecimal("17000000"), updated.price());

        System.out.println("""
                
                ============================================
                    PUB/SUB AT-MOST-ONCE DELIVERY TEST
                ============================================
                Subscriber offline : true
                Message missed     : true
                Message replay     : false
                Stale cache existed: true
                TTL fallback worked: true
                ============================================
                """);
    }

    // ================================================
    // GROUP 6: TARGETED INVALIDATION
    // ================================================

    /**
     * TC09 - Invalidating one product must not
     * invalidate unrelated products.
     */
    @Test
    void shouldInvalidateOnlyTargetProduct() throws InterruptedException {

        ProductResponse productA = createProduct();

        ProductResponse productB = createProduct();

        CaffeineProductCacheAdapter remoteCache = createRemoteCache();

        startRemoteCache(remoteCache);

        productCache.put(productA);

        productCache.put(productB);

        remoteCache.put(productA);

        remoteCache.put(productB);

        publisher.publish(productA.id());

        awaitCondition(() -> remoteCache.get(productA.id()).isMiss(), TIMEOUT);

        assertTrue(remoteCache.get(productB.id()).isHit());

        assertTrue(localCache.get(productB.id()).isHit());

        assertTrue(redisCache.get(productA.id()).isHit());

        assertTrue(redisCache.get(productB.id()).isHit());
    }
}