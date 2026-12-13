
package fstr.mock.flash_commerce.catalog.cache;

import fstr.mock.flash_commerce.catalog.dto.ProductResponse;
import fstr.mock.flash_commerce.catalog.model.Product;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for RedisProductCacheAdapter.
 *
 * Covered features:
 *
 * 1. Positive Cache Hit and Cache Miss.
 * 2. JSON serialization and deserialization.
 * 3. Positive cache TTL.
 * 4. Cache eviction.
 * 5. Redis failure handling (Fail-open).
 * 6. Negative Caching.
 * 7. Negative cache TTL.
 *
 * Redis operations are mocked using Mockito.
 * JsonMapper is a real Jackson 3 instance.
 *
 * No real Redis or PostgreSQL connection is required.
 */
@ExtendWith(MockitoExtension.class)
class RedisProductCacheAdapterTest {

    // Positive cache expires after 5 minutes.
    private static final Duration TTL =
            Duration.ofMinutes(5);

    // Negative cache expires after 30 seconds.
    private static final Duration NEGATIVE_TTL =
            Duration.ofSeconds(30);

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

        // Use a real JsonMapper to verify actual
        // JSON serialization and deserialization.
        jsonMapper = JsonMapper.builder().build();

        // The adapter now requires both positive
        // and negative cache TTL configurations.
        adapter = new RedisProductCacheAdapter(
                redisTemplate,
                jsonMapper,
                TTL,
                NEGATIVE_TTL
        );

        UUID productId = UUID.randomUUID();

        Instant now = Instant.parse(
                "2026-12-20T04:00:00Z"
        );

        // Create sample product for each test.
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

    // ================================================
    // GROUP 1: POSITIVE CACHE & CACHE MISS
    // ================================================

    /**
     * TC01 - Positive Cache Hit.
     *
     * When Redis contains valid product JSON:
     *
     * - Deserialize JSON into ProductResponse.
     * - Return ProductCacheResult with HIT status.
     * - Preserve all product fields.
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
        assertNotNull(result);

        assertEquals(
                ProductCacheResult.Status.HIT,
                result.status()
        );

        assertTrue(result.isHit());

        assertFalse(result.isMiss());

        assertFalse(result.isNotFound());

        assertEquals(
                product,
                result.product()
        );

        // Verify Redis GET is executed exactly once.
        verify(valueOperations, times(1))
                .get(key);
    }

    /**
     * TC02 - Cache Miss.
     *
     * Redis returns null when the key does not exist.
     *
     * This must be interpreted as MISS,
     * not NOT_FOUND.
     *
     * A missing cache key does not mean that
     * the product does not exist in PostgreSQL.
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
        assertEquals(
                ProductCacheResult.Status.MISS,
                result.status()
        );

        assertTrue(result.isMiss());

        assertFalse(result.isHit());

        assertFalse(result.isNotFound());

        assertNull(result.product());

        verify(valueOperations)
                .get(key);
    }

    /**
     * TC03 - Redis Read Failure.
     *
     * Simulate a Redis connection failure.
     *
     * The adapter must return MISS so that
     * ProductQueryService can fall back to PostgreSQL.
     *
     * Infrastructure failure must never be
     * interpreted as PRODUCT_NOT_FOUND.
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

        assertNull(result.product());

        // Redis failure must not trigger
        // any cache write or eviction.
        verify(valueOperations, never())
                .set(
                        anyString(),
                        anyString(),
                        any(Duration.class)
                );

        verify(redisTemplate, never())
                .delete(anyString());
    }

    /**
     * TC04 - Invalid Cached JSON.
     *
     * A cache entry may contain malformed JSON
     * due to corrupted data or incompatible schemas.
     *
     * The adapter must treat it as a cache MISS
     * instead of propagating a Jackson exception.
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

        assertFalse(result.isHit());

        assertFalse(result.isNotFound());

        assertNull(result.product());
    }

    // ================================================
    // GROUP 2: CACHE POPULATION & EVICTION
    // ================================================

    /**
     * TC05 - Populate Positive Cache.
     *
     * When storing a product:
     *
     * - Serialize ProductResponse into JSON.
     * - Build the correct Redis key.
     * - Store JSON with positive cache TTL.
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
        verify(valueOperations, times(1))
                .set(
                        eq(key),
                        eq(expectedJson),
                        eq(TTL)
                );

        verify(valueOperations, never())
                .set(
                        eq(key),
                        eq(NOT_FOUND_MARKER),
                        any(Duration.class)
                );
    }

    /**
     * TC06 - Redis Write Failure.
     *
     * The product has already been loaded from
     * PostgreSQL, but Redis is unavailable.
     *
     * The adapter must not propagate the exception.
     *
     * This allows ProductQueryService to return
     * the database result to the client.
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

        // Verify that a cache write was attempted.
        verify(valueOperations)
                .set(
                        eq(key),
                        anyString(),
                        eq(TTL)
                );
    }

    /**
     * TC07 - Cache Eviction.
     *
     * Positive and negative cache entries use
     * the same Redis key.
     *
     * A single DELETE operation can invalidate
     * either type of cached value.
     */
    @Test
    void shouldDeleteProductCache() {

        // Arrange
        when(redisTemplate.delete(key))
                .thenReturn(true);

        // Act
        adapter.evict(product.id());

        // Assert
        verify(redisTemplate, times(1))
                .delete(key);

        // Eviction does not need to read
        // or deserialize the existing cache entry.
        verify(redisTemplate, never())
                .opsForValue();
    }

    /**
     * TC08 - Redis Eviction Failure.
     *
     * Simulate Redis becoming unavailable
     * during cache invalidation.
     *
     * The adapter must not propagate the exception.
     *
     * PostgreSQL remains the source of truth.
     * A stale cache entry may remain until its TTL
     * expires, so the failure must be logged.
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

        verify(redisTemplate, times(1))
                .delete(key);
    }

    // ================================================
    // GROUP 3: NEGATIVE CACHING
    // ================================================

    /**
     * TC09 - Negative Cache Hit.
     *
     * When Redis contains the special NOT_FOUND marker:
     *
     * - Do not treat it as normal product JSON.
     * - Return NOT_FOUND status.
     * - Do not return a ProductResponse.
     *
     * This allows ProductQueryService to return
     * PRODUCT_NOT_FOUND without accessing PostgreSQL.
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
        assertEquals(
                ProductCacheResult.Status.NOT_FOUND,
                result.status()
        );

        assertTrue(result.isNotFound());

        assertFalse(result.isHit());

        assertFalse(result.isMiss());

        assertNull(result.product());

        verify(valueOperations, times(1))
                .get(key);
    }

    /**
     * TC10 - Populate Negative Cache.
     *
     * A confirmed missing product must be cached
     * using the NOT_FOUND marker.
     *
     * Negative cache TTL must be shorter than
     * positive cache TTL.
     *
     * Expected:
     *
     * Key   : fc:catalog:product:v1:{productId}
     * Value : __NOT_FOUND__
     * TTL   : 30 seconds
     */
    @Test
    void shouldStoreNegativeCacheWithShortTtl() {

        // Arrange
        when(redisTemplate.opsForValue())
                .thenReturn(valueOperations);

        // Act
        adapter.putNotFound(product.id());

        // Assert
        verify(valueOperations, times(1))
                .set(
                        eq(key),
                        eq(NOT_FOUND_MARKER),
                        eq(NEGATIVE_TTL)
                );

        // Negative cache must not use positive TTL.
        verify(valueOperations, never())
                .set(
                        eq(key),
                        eq(NOT_FOUND_MARKER),
                        eq(TTL)
                );
    }

    /**
     * TC11 - Negative Cache Write Failure.
     *
     * PostgreSQL confirms PRODUCT_NOT_FOUND,
     * but Redis becomes unavailable.
     *
     * Failure to populate negative cache must
     * not replace the original business error
     * with a Redis infrastructure exception.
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

        // Verify that negative cache population
        // was attempted with the correct TTL.
        verify(valueOperations, times(1))
                .set(
                        eq(key),
                        eq(NOT_FOUND_MARKER),
                        eq(NEGATIVE_TTL)
                );
    }
}
