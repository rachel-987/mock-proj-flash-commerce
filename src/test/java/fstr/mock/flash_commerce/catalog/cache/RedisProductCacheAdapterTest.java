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

@ExtendWith(MockitoExtension.class)
class RedisProductCacheAdapterTest {

    private static final Duration TTL =
            Duration.ofMinutes(5);

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    private JsonMapper jsonMapper;

    private RedisProductCacheAdapter adapter;

    private ProductResponse product;

    private String key;

    @BeforeEach
    void setUp() {

        jsonMapper = JsonMapper.builder().build();

        adapter = new RedisProductCacheAdapter(
                redisTemplate,
                jsonMapper,
                TTL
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

        key = "fc:catalog:product:v1:" + productId;
    }

    // ========================================
    // TC01 - CACHE HIT
    // ========================================

    @Test
    void shouldDeserializeCachedProduct() {

        String json =
                jsonMapper.writeValueAsString(product);

        when(redisTemplate.opsForValue())
                .thenReturn(valueOperations);

        when(valueOperations.get(key))
                .thenReturn(json);

        ProductResponse response =
                adapter.get(product.id()).orElseThrow();

        assertEquals(product, response);
    }

    // ========================================
    // TC02 - CACHE MISS
    // ========================================

    @Test
    void shouldReturnEmptyWhenKeyNotFound() {

        when(redisTemplate.opsForValue())
                .thenReturn(valueOperations);

        when(valueOperations.get(key))
                .thenReturn(null);

        assertTrue(
                adapter.get(product.id()).isEmpty()
        );
    }

    // ========================================
    // TC03 - REDIS READ FAILURE
    // ========================================

    @Test
    void shouldReturnEmptyWhenRedisReadFails() {

        when(redisTemplate.opsForValue())
                .thenReturn(valueOperations);

        when(valueOperations.get(key))
                .thenThrow(
                        new RedisConnectionFailureException(
                                "Redis unavailable"
                        )
                );

        assertTrue(
                adapter.get(product.id()).isEmpty()
        );
    }

    // ========================================
    // TC04 - INVALID JSON
    // ========================================

    @Test
    void shouldReturnEmptyWhenCachedJsonInvalid() {

        when(redisTemplate.opsForValue())
                .thenReturn(valueOperations);

        when(valueOperations.get(key))
                .thenReturn("invalid-json");

        assertTrue(
                adapter.get(product.id()).isEmpty()
        );
    }

    // ========================================
    // TC05 - POPULATE CACHE WITH TTL
    // ========================================

    @Test
    void shouldStoreProductWithExpiration() {

        when(redisTemplate.opsForValue())
                .thenReturn(valueOperations);

        adapter.put(product);

        verify(valueOperations).set(
                eq(key),
                eq(jsonMapper.writeValueAsString(product)),
                eq(TTL)
        );
    }

    // ========================================
    // TC06 - REDIS WRITE FAILURE
    // ========================================

    @Test
    void shouldNotThrowWhenRedisWriteFails() {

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

        assertDoesNotThrow(
                () -> adapter.put(product)
        );
    }

    // ========================================
    // TC07 - CACHE EVICTION
    // ========================================

    @Test
    void shouldDeleteProductCache() {

        adapter.evict(product.id());

        verify(redisTemplate).delete(key);
    }

    // ========================================
    // TC08 - REDIS EVICTION FAILURE
    // ========================================

    @Test
    void shouldNotThrowWhenRedisEvictionFails() {

        when(redisTemplate.delete(key))
                .thenThrow(
                        new RedisConnectionFailureException(
                                "Redis unavailable"
                        )
                );

        assertDoesNotThrow(
                () -> adapter.evict(product.id())
        );
    }
}