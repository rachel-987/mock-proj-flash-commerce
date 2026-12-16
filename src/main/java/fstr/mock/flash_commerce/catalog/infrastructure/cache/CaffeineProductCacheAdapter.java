package fstr.mock.flash_commerce.catalog.infrastructure.cache;

import fstr.mock.flash_commerce.catalog.application.port.out.ProductCache;
import fstr.mock.flash_commerce.catalog.application.port.out.ProductCacheResult;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import com.github.benmanes.caffeine.cache.stats.CacheStats;

import fstr.mock.flash_commerce.catalog.application.dto.ProductResponse;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.time.Duration;
import java.util.UUID;

/**
 * Local product cache adapter backed by Caffeine.
 * <p>
 * Responsibilities:
 * <p>
 * 1. Store positive product cache entries.
 * 2. Store negative cache entries.
 * 3. Apply different expiration policies.
 * 4. Limit local cache size.
 * 5. Expose cache statistics.
 * <p>
 * All cached data is stored inside the JVM heap.
 * This cache is not shared between application instances.
 */
@Component
@ConditionalOnProperty(
        name = "app.cache.product.local.enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class CaffeineProductCacheAdapter
        implements ProductCache {

    private final Cache<UUID, ProductCacheResult> cache;

    public CaffeineProductCacheAdapter(

            @Value("${app.cache.product.local.maximum-size:10000}") long maximumSize,

            @Value("${app.cache.product.local.ttl:30s}") Duration ttl,

            @Value("${app.cache.product.local.negative-ttl:5s}") Duration negativeTtl) {

        // Fail fast when cache configuration is invalid.
        if (maximumSize <= 0) {

            throw new IllegalArgumentException("Local cache maximum size must be positive");
        }

        if (ttl.isNegative() || ttl.isZero()) {

            throw new IllegalArgumentException("Local positive TTL must be positive");
        }

        if (negativeTtl.isNegative() || negativeTtl.isZero()) {

            throw new IllegalArgumentException("Local negative TTL must be positive");
        }

        // Caffeine uses nanoseconds for expiration.
        long positiveTtlNanos = ttl.toNanos();

        long negativeTtlNanos = negativeTtl.toNanos();

        this.cache = Caffeine.newBuilder()

                // Limit the number of cached entries.
                .maximumSize(maximumSize)

                // Apply different TTLs based on cache status.
                .expireAfter(new Expiry<UUID, ProductCacheResult>() {

                    /**
                     * Calculate TTL for a newly inserted entry.
                     */
                    @Override
                    public long expireAfterCreate(UUID key, ProductCacheResult value, long currentTime) {

                        return calculateTtl(value);
                    }

                    /**
                     * Reset TTL when an entry is replaced.
                     */
                    @Override
                    public long expireAfterUpdate(UUID key, ProductCacheResult value, long currentTime, long currentDuration) {

                        return calculateTtl(value);
                    }

                    /**
                     * Reading must not extend the TTL.
                     *
                     * This prevents frequently accessed
                     * stale data from living indefinitely.
                     */
                    @Override
                    public long expireAfterRead(UUID key, ProductCacheResult value, long currentTime, long currentDuration) {

                        return currentDuration;
                    }

                    private long calculateTtl(ProductCacheResult value) {

                        return switch (value.status()) {

                            case HIT -> positiveTtlNanos;

                            case NOT_FOUND -> negativeTtlNanos;

                            // MISS must never be retained.
                            case MISS -> 0L;
                        };
                    }
                })

                // Enable hit, miss and eviction statistics.
                .recordStats()

                .build();
    }

    /**
     * Look up a product in local JVM memory.
     * <p>
     * Caffeine returns null when an entry is absent
     * or expired. Convert it to the cache port result.
     */
    @Override
    public ProductCacheResult get(UUID productId) {

        ProductCacheResult result = cache.getIfPresent(productId);

        return result == null ? ProductCacheResult.miss() : result;
    }

    /**
     * Store a positive product cache entry.
     */
    @Override
    public void put(ProductResponse product) {

        cache.put(product.id(), ProductCacheResult.hit(product));
    }

    /**
     * Store a negative cache entry with a shorter TTL.
     */
    @Override
    public void putNotFound(UUID productId) {

        cache.put(productId, ProductCacheResult.notFound());
    }

    /**
     * Explicitly invalidate a local cache entry.
     */
    @Override
    public void evict(UUID productId) {

        cache.invalidate(productId);
    }

    /**
     * Return a snapshot of local cache statistics.
     * <p>
     * Useful for testing, monitoring and benchmarking.
     */
    public CacheStats stats() {

        return cache.stats();
    }

    /**
     * Return the estimated number of cached entries.
     * <p>
     * Expired entries may remain in internal structures
     * until cache maintenance is performed.
     */
    public long estimatedSize() {

        return cache.estimatedSize();
    }
}
