
package fstr.mock.flash_commerce.catalog.infrastructure.cache;

import fstr.mock.flash_commerce.catalog.application.port.out.ProductCacheResult;

import fstr.mock.flash_commerce.catalog.application.dto.ProductResponse;
import fstr.mock.flash_commerce.catalog.domain.model.Product;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for RedisProductCacheAdapter.
 *
 * Covered features:
 *
 * 1. Positive cache.
 * 2. Negative cache.
 * 3. JSON serialization and deserialization.
 * 4. Fail-open error handling.
 * 5. Cache eviction.
 * 6. TTL jitter.
 * 7. Configuration validation.
 *
 * Redis operations are mocked using Mockito.
 * JSON serialization uses a real Jackson 3 JsonMapper.
 */
@ExtendWith(MockitoExtension.class)
class RedisProductCacheAdapterTest {

    private static final Duration TTL =
            Duration.ofMinutes(5);

    private static final Duration NEGATIVE_TTL =
            Duration.ofSeconds(30);

    private static final Duration JITTER =
            Duration.ofSeconds(60);

    private static final String KEY_PREFIX =
            "fc:catalog:product:v1:";

    private static final String NOT_FOUND_MARKER =
            "__NOT_FOUND__";

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    private JsonMapper jsonMapper;

    private RedisProductCacheAdapter adapter;

    private ProductResponse product;

    private String key;

    // ================================================
    // TEST SETUP
    // ================================================

    @BeforeEach
    void setUp() {

        jsonMapper = JsonMapper.builder().build();

        // Disable jitter for existing regression tests.
        // This keeps the expected positive TTL deterministic.
        adapter = new RedisProductCacheAdapter(
                redisTemplate,
                jsonMapper,
                TTL,
                NEGATIVE_TTL,
                Duration.ZERO
        );

        UUID productId = UUID.randomUUID();

        Instant now = Instant.parse(
                "2026-12-20T04:00:00Z"
        );

        product = new ProductResponse(
                productId,
                "SS-S24-256GB",
                "Samsung Galaxy S24",
                "Product cache adapter test",
                new BigDecimal("18000000"),
                Product.Status.ACTIVE,
                now,
                now
        );

        key = KEY_PREFIX + productId;
    }

    /**
     * Create an adapter with TTL jitter enabled.
     */
    private RedisProductCacheAdapter createJitterAdapter() {

        return new RedisProductCacheAdapter(
                redisTemplate,
                jsonMapper,
                TTL,
                NEGATIVE_TTL,
                JITTER
        );
    }

    // ================================================
    // GROUP 1: POSITIVE CACHE & CACHE MISS
    // ================================================

    /**
     * TC01 - Deserialize a valid cached product.
     */
    @Test
    void shouldDeserializeCachedProduct() {

        // Arrange
        String json =
                jsonMapper.writeValueAsString(product);

        when(redisTemplate.opsForValue())
                .thenReturn(valueOperations);

        when(valueOperations.get(key))
                .thenReturn(json);

        // Act
        ProductCacheResult result =
                adapter.get(product.id());

        // Assert
        assertTrue(result.isHit());

        assertEquals(product, result.product());

        verify(valueOperations).get(key);
    }

    /**
     * TC02 - A missing Redis key means MISS,
     * not PRODUCT_NOT_FOUND.
     */
    @Test
    void shouldReturnMissWhenKeyNotFound() {

        // Arrange
        when(redisTemplate.opsForValue())
                .thenReturn(valueOperations);

        when(valueOperations.get(key))
                .thenReturn(null);

        // Act
        ProductCacheResult result =
                adapter.get(product.id());

        // Assert
        assertTrue(result.isMiss());

        assertFalse(result.isNotFound());

        assertNull(result.product());
    }

    /**
     * TC03 - Redis read failure must allow
     * fallback to PostgreSQL.
     */
    @Test
    void shouldReturnMissWhenRedisReadFails() {

        // Arrange
        when(redisTemplate.opsForValue())
                .thenReturn(valueOperations);

        when(valueOperations.get(key))
                .thenThrow(
                        new RedisConnectionFailureException(
                                "Redis unavailable"
                        )
                );

        // Act
        ProductCacheResult result =
                assertDoesNotThrow(
                        () -> adapter.get(product.id())
                );

        // Assert
        assertTrue(result.isMiss());

        assertFalse(result.isNotFound());
    }

    /**
     * TC04 - Invalid cached JSON is treated
     * as a cache miss.
     */
    @Test
    void shouldReturnMissWhenCachedJsonInvalid() {

        // Arrange
        when(redisTemplate.opsForValue())
                .thenReturn(valueOperations);

        when(valueOperations.get(key))
                .thenReturn("INVALID_JSON");

        // Act
        ProductCacheResult result =
                assertDoesNotThrow(
                        () -> adapter.get(product.id())
                );

        // Assert
        assertTrue(result.isMiss());

        assertNull(result.product());
    }

    // ================================================
    // GROUP 2: CACHE POPULATION & EVICTION
    // ================================================

    /**
     * TC05 - With jitter disabled, positive cache
     * must use the original configured TTL.
     */
    @Test
    void shouldStoreProductWithExpiration() {

        // Arrange
        when(redisTemplate.opsForValue())
                .thenReturn(valueOperations);

        String expectedJson =
                jsonMapper.writeValueAsString(product);

        // Act
        adapter.put(product);

        // Assert
        verify(valueOperations).set(
                key,
                expectedJson,
                TTL
        );
    }

    /**
     * TC06 - Redis write failure must not
     * propagate to the application service.
     */
    @Test
    void shouldNotThrowWhenRedisWriteFails() {

        // Arrange
        when(redisTemplate.opsForValue())
                .thenReturn(valueOperations);

        doThrow(
                new RedisConnectionFailureException(
                        "Redis unavailable"
                )
        ).when(valueOperations).set(
                eq(key),
                anyString(),
                eq(TTL)
        );

        // Act & Assert
        assertDoesNotThrow(
                () -> adapter.put(product)
        );

        verify(valueOperations).set(
                eq(key),
                anyString(),
                eq(TTL)
        );
    }

    /**
     * TC07 - Delete the correct Redis key.
     */
    @Test
    void shouldDeleteProductCache() {

        // Arrange
        when(redisTemplate.delete(key))
                .thenReturn(true);

        // Act
        adapter.evict(product.id());

        // Assert
        verify(redisTemplate).delete(key);

        verify(redisTemplate, never())
                .opsForValue();
    }

    /**
     * TC08 - Redis eviction failure is fail-open.
     */
    @Test
    void shouldNotThrowWhenRedisEvictionFails() {

        // Arrange
        when(redisTemplate.delete(key))
                .thenThrow(
                        new RedisConnectionFailureException(
                                "Redis unavailable"
                        )
                );

        // Act & Assert
        assertDoesNotThrow(
                () -> adapter.evict(product.id())
        );

        verify(redisTemplate).delete(key);
    }

    // ================================================
    // GROUP 3: NEGATIVE CACHING
    // ================================================

    /**
     * TC09 - Recognize the NOT_FOUND marker.
     */
    @Test
    void shouldRecognizeNegativeCacheMarker() {

        // Arrange
        when(redisTemplate.opsForValue())
                .thenReturn(valueOperations);

        when(valueOperations.get(key))
                .thenReturn(NOT_FOUND_MARKER);

        // Act
        ProductCacheResult result =
                adapter.get(product.id());

        // Assert
        assertTrue(result.isNotFound());

        assertFalse(result.isHit());

        assertFalse(result.isMiss());

        assertNull(result.product());
    }

    /**
     * TC10 - Store negative cache using short TTL.
     */
    @Test
    void shouldStoreNegativeCacheWithShortTtl() {

        // Arrange
        when(redisTemplate.opsForValue())
                .thenReturn(valueOperations);

        // Act
        adapter.putNotFound(product.id());

        // Assert
        verify(valueOperations).set(
                key,
                NOT_FOUND_MARKER,
                NEGATIVE_TTL
        );
    }

    /**
     * TC11 - Negative cache write failure
     * must not propagate.
     */
    @Test
    void shouldNotThrowWhenNegativeCacheWriteFails() {

        // Arrange
        when(redisTemplate.opsForValue())
                .thenReturn(valueOperations);

        doThrow(
                new RedisConnectionFailureException(
                        "Redis unavailable"
                )
        ).when(valueOperations).set(
                eq(key),
                eq(NOT_FOUND_MARKER),
                eq(NEGATIVE_TTL)
        );

        // Act & Assert
        assertDoesNotThrow(
                () -> adapter.putNotFound(product.id())
        );

        verify(valueOperations).set(
                key,
                NOT_FOUND_MARKER,
                NEGATIVE_TTL
        );
    }

    // ================================================
    // GROUP 4: TTL JITTER
    // ================================================

    /**
     * TC12 - Randomized positive TTL must remain
     * within the configured range.
     *
     * Expected range: 300 - 360 seconds.
     */
    @Test
    void shouldGeneratePositiveTtlWithinConfiguredRange() {

        // Arrange
        RedisProductCacheAdapter jitterAdapter =
                createJitterAdapter();

        when(redisTemplate.opsForValue())
                .thenReturn(valueOperations);

        ArgumentCaptor<Duration> ttlCaptor =
                ArgumentCaptor.forClass(Duration.class);

        int samples = 1000;

        // Act
        for (int i = 0; i < samples; i++) {

            jitterAdapter.put(product);
        }

        // Capture the TTL used for every cache write.
        verify(valueOperations, times(samples))
                .set(
                        eq(key),
                        anyString(),
                        ttlCaptor.capture()
                );

        List<Duration> generatedTtls =
                ttlCaptor.getAllValues();

        // Assert
        assertEquals(samples, generatedTtls.size());

        for (Duration actualTtl : generatedTtls) {

            assertTrue(
                    actualTtl.compareTo(TTL) >= 0,
                    "TTL must not be below base TTL"
            );

            assertTrue(
                    actualTtl.compareTo(
                            TTL.plus(JITTER)
                    ) <= 0,
                    "TTL must not exceed maximum TTL"
            );
        }

        // Analyze the generated TTL distribution.
        long minTtl = generatedTtls.stream()
                .mapToLong(Duration::toSeconds)
                .min()
                .orElseThrow();

        long maxTtl = generatedTtls.stream()
                .mapToLong(Duration::toSeconds)
                .max()
                .orElseThrow();

        double averageTtl = generatedTtls.stream()
                .mapToLong(Duration::toSeconds)
                .average()
                .orElseThrow();

        long distinctTtls = generatedTtls.stream()
                .distinct()
                .count();

        System.out.println("""
                
                ========================================
                      TTL JITTER UNIT TEST
                ========================================
                Samples          : %d
                Base TTL         : %d seconds
                Maximum jitter   : %d seconds
                Minimum TTL      : %d seconds
                Maximum TTL      : %d seconds
                Average TTL      : %.2f seconds
                Distinct TTLs    : %d
                ========================================
                """.formatted(
                samples,
                TTL.toSeconds(),
                JITTER.toSeconds(),
                minTtl,
                maxTtl,
                averageTtl,
                distinctTtls
        ));

        // Do not assert an exact random distribution.
    }

    /**
     * TC13 - Zero jitter preserves the original TTL.
     */
    @Test
    void shouldUseFixedTtlWhenJitterDisabled() {

        // Arrange
        when(redisTemplate.opsForValue())
                .thenReturn(valueOperations);

        int samples = 100;

        // Act
        for (int i = 0; i < samples; i++) {

            adapter.put(product);
        }

        // Assert
        verify(valueOperations, times(samples))
                .set(
                        eq(key),
                        anyString(),
                        eq(TTL)
                );
    }

    /**
     * TC14 - Positive cache jitter must not
     * affect negative cache expiration.
     */
    @Test
    void shouldNotApplyJitterToNegativeCache() {

        // Arrange
        RedisProductCacheAdapter jitterAdapter =
                createJitterAdapter();

        when(redisTemplate.opsForValue())
                .thenReturn(valueOperations);

        int samples = 100;

        // Act
        for (int i = 0; i < samples; i++) {

            jitterAdapter.putNotFound(product.id());
        }

        // Assert
        verify(valueOperations, times(samples))
                .set(
                        key,
                        NOT_FOUND_MARKER,
                        NEGATIVE_TTL
                );
    }

    // ================================================
    // GROUP 5: CONFIGURATION VALIDATION
    // ================================================

    /**
     * TC15 - Reject invalid positive cache TTL.
     */
    @Test
    void shouldRejectInvalidPositiveTtl() {

        assertAll(

                () -> assertThrows(
                        IllegalArgumentException.class,
                        () -> new RedisProductCacheAdapter(
                                redisTemplate,
                                jsonMapper,
                                Duration.ZERO,
                                NEGATIVE_TTL,
                                JITTER
                        )
                ),

                () -> assertThrows(
                        IllegalArgumentException.class,
                        () -> new RedisProductCacheAdapter(
                                redisTemplate,
                                jsonMapper,
                                Duration.ofSeconds(-1),
                                NEGATIVE_TTL,
                                JITTER
                        )
                )
        );
    }

    /**
     * TC16 - Reject invalid negative cache TTL.
     */
    @Test
    void shouldRejectInvalidNegativeTtl() {

        assertAll(

                () -> assertThrows(
                        IllegalArgumentException.class,
                        () -> new RedisProductCacheAdapter(
                                redisTemplate,
                                jsonMapper,
                                TTL,
                                Duration.ZERO,
                                JITTER
                        )
                ),

                () -> assertThrows(
                        IllegalArgumentException.class,
                        () -> new RedisProductCacheAdapter(
                                redisTemplate,
                                jsonMapper,
                                TTL,
                                Duration.ofSeconds(-1),
                                JITTER
                        )
                )
        );
    }

    /**
     * TC17 - Reject negative jitter configuration.
     *
     * Zero jitter is valid and disables randomization.
     * Negative jitter is invalid.
     */
    @Test
    void shouldRejectNegativeJitter() {

        assertThrows(
                IllegalArgumentException.class,
                () -> new RedisProductCacheAdapter(
                        redisTemplate,
                        jsonMapper,
                        TTL,
                        NEGATIVE_TTL,
                        Duration.ofSeconds(-1)
                )
        );
    }
}
