package fstr.mock.flash_commerce.shared.cache;

import fstr.mock.flash_commerce.catalog.dto.ProductResponse;
import fstr.mock.flash_commerce.catalog.model.Product;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;

import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
        "app.scheduling.enabled=false",
        "spring.jpa.show-sql=false",
        "logging.level.org.hibernate.SQL=OFF"
})
class RedisIntegrationTest {

    private static final String PREFIX =
            "fc:lab:test:";

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private RedisConnectionFactory connectionFactory;

    @Autowired
    private JsonMapper jsonMapper;

    private final List<String> testKeys =
            new ArrayList<>();

    // ========================================
    // TEST DATA & CLEANUP
    // ========================================

    private String createKey(String name) {

        String key = PREFIX
                + name
                + ":"
                + UUID.randomUUID();

        testKeys.add(key);

        return key;
    }

    @AfterEach
    void cleanUp() {

        if (!testKeys.isEmpty()) {

            redisTemplate.delete(testKeys);
        }
    }

    // ========================================
    // TC01 - CONNECTION
    // ========================================

    @Test
    void shouldConnectToRedis() {

        try (RedisConnection connection =
                     connectionFactory.getConnection()) {

            String response = connection.ping();

            assertEquals("PONG", response);

            System.out.println(
                    "REDIS CONNECTION: " + response
            );
        }
    }

    // ========================================
    // TC02 - STRING
    // ========================================

    @Test
    void shouldSetAndGetString() {

        String key = createKey("string");

        redisTemplate.opsForValue().set(
                key,
                "Samsung Galaxy S24"
        );

        String value = redisTemplate
                .opsForValue()
                .get(key);

        assertEquals(
                "Samsung Galaxy S24",
                value
        );

        assertEquals(
                Boolean.TRUE,
                redisTemplate.hasKey(key)
        );
    }

    // ========================================
    // TC03 - TTL
    // ========================================

    @Test
    void shouldSetValueWithExpiration() {

        String key = createKey("ttl");

        redisTemplate.opsForValue().set(
                key,
                "Temporary value",
                Duration.ofSeconds(60)
        );

        Long ttl = redisTemplate.getExpire(
                key,
                TimeUnit.SECONDS
        );

        assertNotNull(ttl);

        assertTrue(ttl > 0);
        assertTrue(ttl <= 60);
    }

    // ========================================
    // TC04 - KEY EXPIRATION
    // ========================================

    @Test
    void shouldExpireKeyAutomatically()
            throws InterruptedException {

        String key = createKey("expiration");

        redisTemplate.opsForValue().set(
                key,
                "Temporary",
                Duration.ofMillis(200)
        );

        long deadline = System.nanoTime()
                + TimeUnit.SECONDS.toNanos(3);

        while (Boolean.TRUE.equals(
                redisTemplate.hasKey(key)
        ) && System.nanoTime() < deadline) {

            Thread.sleep(50);
        }

        assertNull(
                redisTemplate.opsForValue().get(key)
        );

        assertEquals(
                Boolean.FALSE,
                redisTemplate.hasKey(key)
        );

        assertEquals(
                -2L,
                redisTemplate.getExpire(key)
        );
    }

    // ========================================
    // TC05 - COUNTER
    // ========================================

    @Test
    void shouldIncrementCounterAtomically() {

        String key = createKey("counter");

        redisTemplate.opsForValue().set(
                key,
                "0"
        );

        Long first = redisTemplate
                .opsForValue()
                .increment(key);

        Long second = redisTemplate
                .opsForValue()
                .increment(key, 10);

        Long third = redisTemplate
                .opsForValue()
                .decrement(key);

        assertEquals(1L, first);
        assertEquals(11L, second);
        assertEquals(10L, third);

        assertEquals(
                "10",
                redisTemplate.opsForValue().get(key)
        );
    }

    // ========================================
    // TC06 - SET NX
    // ========================================

    @Test
    void shouldSetValueOnlyWhenKeyNotExists() {

        String key = createKey("set-nx");

        Boolean first = redisTemplate
                .opsForValue()
                .setIfAbsent(
                        key,
                        "OWNER-A",
                        Duration.ofSeconds(60)
                );

        Boolean second = redisTemplate
                .opsForValue()
                .setIfAbsent(
                        key,
                        "OWNER-B",
                        Duration.ofSeconds(60)
                );

        assertEquals(Boolean.TRUE, first);
        assertEquals(Boolean.FALSE, second);

        assertEquals(
                "OWNER-A",
                redisTemplate.opsForValue().get(key)
        );
    }

    // ========================================
    // TC07 - HASH
    // ========================================

    @Test
    void shouldPerformHashOperations() {

        String key = createKey("hash");

        redisTemplate.opsForHash().put(
                key,
                "name",
                "Samsung Galaxy S24"
        );

        redisTemplate.opsForHash().put(
                key,
                "price",
                "18000000"
        );

        redisTemplate.opsForHash().put(
                key,
                "status",
                "ACTIVE"
        );

        assertEquals(
                "18000000",
                redisTemplate.opsForHash().get(
                        key,
                        "price"
                )
        );

        redisTemplate.opsForHash().put(
                key,
                "price",
                "17000000"
        );

        assertEquals(
                "17000000",
                redisTemplate.opsForHash().get(
                        key,
                        "price"
                )
        );

        assertEquals(
                3L,
                redisTemplate.opsForHash().size(key)
        );
    }

    // ========================================
    // TC08 - LIST
    // ========================================

    @Test
    void shouldPerformListOperations() {

        String key = createKey("list");

        redisTemplate.opsForList().rightPushAll(
                key,
                "ORDER-001",
                "ORDER-002",
                "ORDER-003"
        );

        String first = redisTemplate
                .opsForList()
                .leftPop(key);

        assertEquals("ORDER-001", first);

        List<String> remaining = redisTemplate
                .opsForList()
                .range(key, 0, -1);

        assertEquals(
                List.of("ORDER-002", "ORDER-003"),
                remaining
        );
    }

    // ========================================
    // TC09 - SET
    // ========================================

    @Test
    void shouldPerformSetOperations() {

        String key = createKey("set");

        redisTemplate.opsForSet().add(
                key,
                "CUSTOMER-A",
                "CUSTOMER-B",
                "CUSTOMER-A"
        );

        Set<String> members = redisTemplate
                .opsForSet()
                .members(key);

        assertEquals(
                Set.of("CUSTOMER-A", "CUSTOMER-B"),
                members
        );

        assertEquals(
                2L,
                redisTemplate.opsForSet().size(key)
        );

        assertEquals(
                Boolean.TRUE,
                redisTemplate.opsForSet().isMember(
                        key,
                        "CUSTOMER-A"
                )
        );
    }

    // ========================================
    // TC10 - SORTED SET
    // ========================================

    @Test
    void shouldPerformSortedSetOperations() {

        String key = createKey("sorted-set");

        redisTemplate.opsForZSet().add(
                key,
                "SAMSUNG-S24",
                100
        );

        redisTemplate.opsForZSet().add(
                key,
                "IPHONE-15",
                80
        );

        redisTemplate.opsForZSet().add(
                key,
                "XIAOMI-14",
                50
        );

        redisTemplate.opsForZSet().incrementScore(
                key,
                "IPHONE-15",
                30
        );

        Set<ZSetOperations.TypedTuple<String>> ranking =
                redisTemplate.opsForZSet()
                        .reverseRangeWithScores(
                                key,
                                0,
                                -1
                        );

        assertNotNull(ranking);
        assertEquals(3, ranking.size());

        ZSetOperations.TypedTuple<String> first =
                ranking.iterator().next();

        assertEquals(
                "IPHONE-15",
                first.getValue()
        );

        assertEquals(
                110.0,
                first.getScore()
        );

        assertEquals(
                0L,
                redisTemplate.opsForZSet().reverseRank(
                        key,
                        "IPHONE-15"
                )
        );
    }

    // ========================================
    // TC11 - JSON SERIALIZATION
    // ========================================

    @Test
    void shouldSerializeAndDeserializeProduct() {

        String key = createKey("product-json");

        Instant now = Instant.parse(
                "2026-12-20T04:00:00Z"
        );

        ProductResponse product = new ProductResponse(
                UUID.randomUUID(),
                "SS-S24-256GB",
                "Samsung Galaxy S24",
                "Redis serialization test",
                new BigDecimal("18000000"),
                Product.Status.ACTIVE,
                now,
                now
        );

        // Java Object -> JSON

        String json =
                jsonMapper.writeValueAsString(product);

        // Save JSON to Redis

        redisTemplate.opsForValue().set(
                key,
                json,
                Duration.ofMinutes(5)
        );

        // Read JSON from Redis

        String cachedJson =
                redisTemplate.opsForValue().get(key);

        assertNotNull(cachedJson);

        // JSON -> Java Object

        ProductResponse cachedProduct =
                jsonMapper.readValue(
                        cachedJson,
                        ProductResponse.class
                );

        assertEquals(product, cachedProduct);

        assertEquals(
                product.id(),
                cachedProduct.id()
        );

        assertEquals(
                product.price(),
                cachedProduct.price()
        );

        assertEquals(
                product.status(),
                cachedProduct.status()
        );

        assertEquals(
                product.createdAt(),
                cachedProduct.createdAt()
        );

        System.out.println("""

                ========================================
                    REDIS SERIALIZATION TEST
                ========================================
                Key  : %s
                JSON : %s
                ========================================
                """.formatted(
                key,
                cachedJson
        ));
    }

    // ========================================
    // TC12 - CONCURRENT ATOMIC INCREMENT
    // ========================================

    @Test
    void shouldIncrementWithoutLostUpdate()
            throws Exception {

        String key = createKey("concurrent-counter");

        int requests = 1000;
        int threads = 50;

        redisTemplate.opsForValue().set(
                key,
                "0"
        );

        ExecutorService executor =
                Executors.newFixedThreadPool(threads);

        CountDownLatch start =
                new CountDownLatch(1);

        List<Future<Long>> futures =
                new ArrayList<>();

        long duration;

        try {

            for (int i = 0; i < requests; i++) {

                Future<Long> future =
                        executor.submit(() -> {

                            start.await();

                            return redisTemplate
                                    .opsForValue()
                                    .increment(key);
                        });

                futures.add(future);
            }

            long startTime = System.nanoTime();

            start.countDown();

            for (Future<Long> future : futures) {

                assertNotNull(
                        future.get(
                                10,
                                TimeUnit.SECONDS
                        )
                );
            }

            duration = TimeUnit.NANOSECONDS.toMillis(
                    System.nanoTime() - startTime
            );

        } finally {

            executor.shutdownNow();

            assertTrue(
                    executor.awaitTermination(
                            10,
                            TimeUnit.SECONDS
                    )
            );
        }

        String finalValue = redisTemplate
                .opsForValue()
                .get(key);

        assertNotNull(finalValue);

        long actual = Long.parseLong(finalValue);

        assertEquals(requests, actual);

        System.out.println("""

                ========================================
                    REDIS CONCURRENT INCREMENT TEST
                ========================================
                Requests     : %d
                Threads      : %d
                Initial value: 0
                Final value  : %d
                Lost updates : %d
                Duration     : %d ms
                ========================================
                """.formatted(
                requests,
                threads,
                actual,
                requests - actual,
                duration
        ));
    }

    // ========================================
// TC13 - NON-ATOMIC GET + SET
// ========================================

    @Test
    void shouldDemonstrateLostUpdateWithGetAndSet()
            throws Exception {

        String key = createKey("non-atomic-counter");

        int requests = 1000;
        int threads = 50;

        redisTemplate.opsForValue().set(key, "0");

        ExecutorService executor =
                Executors.newFixedThreadPool(threads);

        CountDownLatch start = new CountDownLatch(1);

        List<Future<?>> futures = new ArrayList<>();

        long duration;

        try {

            for (int i = 0; i < requests; i++) {

                futures.add(executor.submit(() -> {

                    start.await();

                    // READ
                    String value = redisTemplate
                            .opsForValue()
                            .get(key);

                    // MODIFY
                    long counter = Long.parseLong(value);

                    counter++;

                    // WRITE
                    redisTemplate.opsForValue().set(
                            key,
                            String.valueOf(counter)
                    );

                    return null;
                }));
            }

            long startTime = System.nanoTime();

            start.countDown();

            for (Future<?> future : futures) {

                future.get(10, TimeUnit.SECONDS);
            }

            duration = TimeUnit.NANOSECONDS.toMillis(
                    System.nanoTime() - startTime
            );

        } finally {

            executor.shutdownNow();

            assertTrue(
                    executor.awaitTermination(
                            10,
                            TimeUnit.SECONDS
                    )
            );
        }

        String finalValue = redisTemplate
                .opsForValue()
                .get(key);

        assertNotNull(finalValue);

        long actual = Long.parseLong(finalValue);

        assertTrue(actual > 0);
        assertTrue(actual <= requests);

        System.out.println("""

            ========================================
                REDIS NON-ATOMIC GET + SET TEST
            ========================================
            Requests     : %d
            Threads      : %d
            Initial value: 0
            Final value  : %d
            Lost updates : %d
            Duration     : %d ms
            ========================================
            """.formatted(
                requests,
                threads,
                actual,
                requests - actual,
                duration
        ));
    }
}