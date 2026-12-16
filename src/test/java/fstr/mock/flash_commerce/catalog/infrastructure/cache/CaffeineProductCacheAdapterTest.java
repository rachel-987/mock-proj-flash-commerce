
package fstr.mock.flash_commerce.catalog.infrastructure.cache;

import fstr.mock.flash_commerce.catalog.application.port.out.ProductCacheResult;

import fstr.mock.flash_commerce.catalog.application.dto.ProductResponse;
import fstr.mock.flash_commerce.catalog.domain.model.Product;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for the actual production Caffeine adapter.
 *
 * Unlike Mockito-based tests, these tests use
 * a real Caffeine cache instance.
 */
class CaffeineProductCacheAdapterTest {

    private static final long MAXIMUM_SIZE = 100;

    private static final Duration POSITIVE_TTL =
            Duration.ofSeconds(30);

    private static final Duration NEGATIVE_TTL =
            Duration.ofSeconds(5);

    private CaffeineProductCacheAdapter adapter;

    private ProductResponse product;

    private UUID productId;

    @BeforeEach
    void setUp() {

        adapter = new CaffeineProductCacheAdapter(
                MAXIMUM_SIZE,
                POSITIVE_TTL,
                NEGATIVE_TTL
        );

        productId = UUID.randomUUID();

        Instant now = Instant.parse(
                "2026-12-20T04:00:00Z"
        );

        product = new ProductResponse(
                productId,
                "SS-S24-256GB",
                "Samsung Galaxy S24",
                "Caffeine adapter test",
                new BigDecimal("18000000"),
                Product.Status.ACTIVE,
                now,
                now
        );
    }

    /**
     * TC01 - Absent cache entry must return MISS.
     */
    @Test
    void shouldReturnMissWhenProductIsNotCached() {

        ProductCacheResult result =
                adapter.get(productId);

        assertTrue(result.isMiss());

        assertNull(result.product());
    }

    /**
     * TC02 - Positive cache stores the original DTO.
     */
    @Test
    void shouldStorePositiveCacheEntry() {

        adapter.put(product);

        ProductCacheResult result =
                adapter.get(productId);

        assertTrue(result.isHit());

        assertSame(product, result.product());
    }

    /**
     * TC03 - Negative cache stores NOT_FOUND status.
     */
    @Test
    void shouldStoreNegativeCacheEntry() {

        adapter.putNotFound(productId);

        ProductCacheResult result =
                adapter.get(productId);

        assertTrue(result.isNotFound());

        assertNull(result.product());
    }

    /**
     * TC04 - A positive entry can replace
     * a previously cached negative entry.
     */
    @Test
    void shouldReplaceNegativeCacheWithPositiveCache() {

        adapter.putNotFound(productId);

        assertTrue(adapter.get(productId).isNotFound());

        adapter.put(product);

        ProductCacheResult result =
                adapter.get(productId);

        assertTrue(result.isHit());

        assertSame(product, result.product());
    }

    /**
     * TC05 - Invalidate positive cache.
     */
    @Test
    void shouldEvictPositiveCacheEntry() {

        adapter.put(product);

        adapter.evict(productId);

        assertTrue(adapter.get(productId).isMiss());
    }

    /**
     * TC06 - Invalidate negative cache.
     */
    @Test
    void shouldEvictNegativeCacheEntry() {

        adapter.putNotFound(productId);

        adapter.evict(productId);

        assertTrue(adapter.get(productId).isMiss());
    }

    /**
     * TC07 - Positive and negative cache must use
     * different expiration durations.
     *
     * Use short test TTLs to avoid waiting
     * for production expiration values.
     */
    @Test
    void shouldExpireNegativeCacheBeforePositiveCache()
            throws InterruptedException {

        CaffeineProductCacheAdapter shortTtlAdapter =
                new CaffeineProductCacheAdapter(
                        MAXIMUM_SIZE,
                        Duration.ofSeconds(30),
                        Duration.ofMillis(100)
                );

        UUID missingId = UUID.randomUUID();

        shortTtlAdapter.put(product);

        shortTtlAdapter.putNotFound(missingId);

        long deadline = System.nanoTime()
                + Duration.ofSeconds(5).toNanos();

        // Wait until the negative entry expires.
        // Polling avoids relying on one exact sleep duration.
        while (!shortTtlAdapter.get(missingId).isMiss()
                && System.nanoTime() < deadline) {

            Thread.sleep(10);
        }

        assertTrue(
                shortTtlAdapter.get(missingId).isMiss()
        );

        assertTrue(
                shortTtlAdapter.get(productId).isHit()
        );

        System.out.println(
                "CAFFEINE VARIABLE TTL TEST PASSED"
        );
    }

    /**
     * TC08 - Verify hit and miss statistics.
     */
    @Test
    void shouldRecordLocalCacheStatistics() {

        adapter.put(product);

        UUID missingId = UUID.randomUUID();

        for (int i = 0; i < 900; i++) {

            assertTrue(adapter.get(productId).isHit());
        }

        for (int i = 0; i < 100; i++) {

            assertTrue(adapter.get(missingId).isMiss());
        }

        assertEquals(900L, adapter.stats().hitCount());

        assertEquals(100L, adapter.stats().missCount());

        assertEquals(
                0.9,
                adapter.stats().hitRate(),
                0.000001
        );
    }

    /**
     * TC09 - Reject invalid maximum size.
     */
    @Test
    void shouldRejectInvalidMaximumSize() {

        assertThrows(
                IllegalArgumentException.class,
                () -> new CaffeineProductCacheAdapter(
                        0,
                        POSITIVE_TTL,
                        NEGATIVE_TTL
                )
        );
    }

    /**
     * TC10 - Reject invalid TTL configuration.
     */
    @Test
    void shouldRejectInvalidTtlConfiguration() {

        assertAll(

                () -> assertThrows(
                        IllegalArgumentException.class,
                        () -> new CaffeineProductCacheAdapter(
                                MAXIMUM_SIZE,
                                Duration.ZERO,
                                NEGATIVE_TTL
                        )
                ),

                () -> assertThrows(
                        IllegalArgumentException.class,
                        () -> new CaffeineProductCacheAdapter(
                                MAXIMUM_SIZE,
                                POSITIVE_TTL,
                                Duration.ZERO
                        )
                )
        );
    }
}
