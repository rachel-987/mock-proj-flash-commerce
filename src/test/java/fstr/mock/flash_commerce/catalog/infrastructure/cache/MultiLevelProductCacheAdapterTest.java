
package fstr.mock.flash_commerce.catalog.infrastructure.cache;

import fstr.mock.flash_commerce.catalog.application.port.out.ProductCacheResult;

import fstr.mock.flash_commerce.catalog.application.dto.ProductResponse;
import fstr.mock.flash_commerce.catalog.domain.model.Product;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.mockito.InjectMocks;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for MultiLevelProductCacheAdapter.
 *
 * Verify:
 *
 * 1. L1 read priority.
 * 2. L2 fallback.
 * 3. Positive and negative cache promotion.
 * 4. Dual-level cache population.
 * 5. Dual-level cache invalidation.
 * 6. Invalidation failure handling.
 *
 * Both cache providers are mocked.
 */
@ExtendWith(MockitoExtension.class)
class MultiLevelProductCacheAdapterTest {

    @Mock
    private CaffeineProductCacheAdapter localCache;

    @Mock
    private RedisProductCacheAdapter distributedCache;

    @InjectMocks
    private MultiLevelProductCacheAdapter adapter;

    private UUID productId;

    private ProductResponse product;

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
                "Multi-level cache test",
                new BigDecimal("18000000"),
                Product.Status.ACTIVE,
                now,
                now
        );
    }

    // ================================================
    // GROUP 1: L1 CACHE HIT
    // ================================================

    /**
     * TC01 - Positive L1 hit must bypass Redis.
     */
    @Test
    void shouldReturnLocalProductWithoutAccessingRedis() {

        // Arrange
        when(localCache.get(productId))
                .thenReturn(ProductCacheResult.hit(product));

        // Act
        ProductCacheResult result =
                adapter.get(productId);

        // Assert
        assertTrue(result.isHit());

        assertSame(product, result.product());

        verify(localCache).get(productId);

        verifyNoInteractions(distributedCache);
    }

    /**
     * TC02 - Negative L1 hit must bypass Redis.
     */
    @Test
    void shouldReturnLocalNegativeCacheWithoutAccessingRedis() {

        // Arrange
        when(localCache.get(productId))
                .thenReturn(ProductCacheResult.notFound());

        // Act
        ProductCacheResult result =
                adapter.get(productId);

        // Assert
        assertTrue(result.isNotFound());

        assertNull(result.product());

        verifyNoInteractions(distributedCache);

        // Do not refresh TTL during a cache hit.
        verify(localCache, never())
                .putNotFound(productId);
    }

    // ================================================
    // GROUP 2: CACHE PROMOTION
    // ================================================

    /**
     * TC03 - L1 MISS and L2 HIT.
     *
     * Redis data must be promoted into Caffeine.
     */
    @Test
    void shouldPromoteRedisProductIntoLocalCache() {

        // Arrange
        when(localCache.get(productId))
                .thenReturn(ProductCacheResult.miss());

        when(distributedCache.get(productId))
                .thenReturn(ProductCacheResult.hit(product));

        // Act
        ProductCacheResult result =
                adapter.get(productId);

        // Assert
        assertTrue(result.isHit());

        assertEquals(product, result.product());

        InOrder order = inOrder(
                localCache,
                distributedCache
        );

        order.verify(localCache).get(productId);

        order.verify(distributedCache).get(productId);

        order.verify(localCache).put(product);

        // Promotion must not refresh Redis TTL.
        verify(distributedCache, never())
                .put(any(ProductResponse.class));
    }

    /**
     * TC04 - L2 negative cache must be promoted
     * into L1 using the local negative TTL.
     */
    @Test
    void shouldPromoteRedisNegativeCacheIntoLocalCache() {

        // Arrange
        when(localCache.get(productId))
                .thenReturn(ProductCacheResult.miss());

        when(distributedCache.get(productId))
                .thenReturn(ProductCacheResult.notFound());

        // Act
        ProductCacheResult result =
                adapter.get(productId);

        // Assert
        assertTrue(result.isNotFound());

        verify(localCache)
                .putNotFound(productId);

        verify(distributedCache, never())
                .putNotFound(productId);
    }

    /**
     * TC05 - Both cache levels return MISS.
     *
     * Database loading must remain outside the adapter.
     */
    @Test
    void shouldReturnMissWhenBothCacheLevelsMiss() {

        // Arrange
        when(localCache.get(productId))
                .thenReturn(ProductCacheResult.miss());

        when(distributedCache.get(productId))
                .thenReturn(ProductCacheResult.miss());

        // Act
        ProductCacheResult result =
                adapter.get(productId);

        // Assert
        assertTrue(result.isMiss());

        verify(localCache).get(productId);

        verify(distributedCache).get(productId);

        verifyNoMoreInteractions(
                localCache,
                distributedCache
        );
    }

    // ================================================
    // GROUP 3: CACHE POPULATION
    // ================================================

    /**
     * TC06 - Populate positive cache in both levels.
     */
    @Test
    void shouldPopulateBothCacheLevels() {

        // Act
        adapter.put(product);

        // Assert
        verify(localCache).put(product);

        verify(distributedCache).put(product);
    }

    /**
     * TC07 - Verify distributed cache is written first.
     */
    @Test
    void shouldWriteRedisBeforeLocalCache() {

        // Act
        adapter.put(product);

        // Assert
        InOrder order = inOrder(
                distributedCache,
                localCache
        );

        order.verify(distributedCache).put(product);

        order.verify(localCache).put(product);
    }

    /**
     * TC08 - Populate negative cache in both levels.
     */
    @Test
    void shouldPopulateBothNegativeCacheLevels() {

        // Act
        adapter.putNotFound(productId);

        // Assert
        InOrder order = inOrder(
                distributedCache,
                localCache
        );

        order.verify(distributedCache)
                .putNotFound(productId);

        order.verify(localCache)
                .putNotFound(productId);
    }

    // ================================================
    // GROUP 4: CACHE INVALIDATION
    // ================================================

    /**
     * TC09 - Invalidate both cache levels.
     */
    @Test
    void shouldInvalidateBothCacheLevels() {

        // Act
        adapter.evict(productId);

        // Assert
        verify(distributedCache).evict(productId);

        verify(localCache).evict(productId);
    }

    /**
     * TC10 - Redis must be evicted before Caffeine.
     */
    @Test
    void shouldInvalidateRedisBeforeLocalCache() {

        // Act
        adapter.evict(productId);

        // Assert
        InOrder order = inOrder(
                distributedCache,
                localCache
        );

        order.verify(distributedCache)
                .evict(productId);

        order.verify(localCache)
                .evict(productId);
    }

    /**
     * TC11 - Local invalidation must still be attempted
     * when distributed invalidation unexpectedly fails.
     *
     * Normal Redis connection failures are already
     * handled inside RedisProductCacheAdapter.
     */
    @Test
    void shouldInvalidateLocalCacheEvenWhenRedisEvictionThrows() {

        // Arrange
        IllegalStateException failure =
                new IllegalStateException(
                        "Unexpected distributed cache failure"
                );

        doThrow(failure)
                .when(distributedCache)
                .evict(productId);

        // Act
        IllegalStateException ex = assertThrows(
                IllegalStateException.class,
                () -> adapter.evict(productId)
        );

        // Assert
        assertSame(failure, ex);

        verify(localCache).evict(productId);
    }

    // ================================================
    // GROUP 5: REPEATED LOCAL CACHE HITS
    // ================================================

    /**
     * TC12 - 1000 L1 hits must not access Redis.
     */
    @Test
    void shouldAvoidRedisForRepeatedLocalCacheHits() {

        // Arrange
        int requests = 1000;

        when(localCache.get(productId))
                .thenReturn(ProductCacheResult.hit(product));

        // Act
        for (int i = 0; i < requests; i++) {

            ProductCacheResult result =
                    adapter.get(productId);

            assertTrue(result.isHit());

            assertEquals(product, result.product());
        }

        // Assert
        verify(localCache, times(requests))
                .get(productId);

        verifyNoInteractions(distributedCache);

        System.out.println("""
                
                ========================================
                    MULTI-LEVEL CACHE UNIT TEST
                ========================================
                Requests           : %d
                L1 cache hits      : %d
                Verified L2 calls  : 0
                Redis calls avoided: %d
                ========================================
                """.formatted(
                requests,
                requests,
                requests
        ));
    }
}
