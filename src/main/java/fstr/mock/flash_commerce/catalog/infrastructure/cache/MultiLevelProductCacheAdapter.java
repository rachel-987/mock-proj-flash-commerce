package fstr.mock.flash_commerce.catalog.infrastructure.cache;

import fstr.mock.flash_commerce.catalog.application.port.out.ProductCache;
import fstr.mock.flash_commerce.catalog.application.port.out.ProductCacheResult;

import fstr.mock.flash_commerce.catalog.application.dto.ProductResponse;

import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.util.UUID;

/**
 * Multi-level product cache adapter.
 * <p>
 * L1: Caffeine - local in-memory cache.
 * L2: Redis - shared distributed cache.
 * <p>
 * Responsibilities:
 * <p>
 * 1. Read L1 before L2.
 * 2. Promote L2 entries into L1.
 * 3. Populate both cache levels.
 * 4. Invalidate both cache levels.
 * <p>
 * Database loading and Single Flight coordination
 * remain the responsibility of ProductQueryService.
 */
@Primary
@Component
@ConditionalOnProperty(
        name = "app.cache.product.local.enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class MultiLevelProductCacheAdapter
        implements ProductCache {

    private final CaffeineProductCacheAdapter localCache;

    private final RedisProductCacheAdapter distributedCache;

    public MultiLevelProductCacheAdapter(CaffeineProductCacheAdapter localCache, RedisProductCacheAdapter distributedCache) {

        this.localCache = localCache;

        this.distributedCache = distributedCache;
    }

    /**
     * Read cache using the following priority:
     * <p>
     * 1. L1 Caffeine.
     * 2. L2 Redis.
     * 3. Return MISS to ProductQueryService.
     */
    @Override
    public ProductCacheResult get(UUID productId) {

        // STEP 1: Check local cache.
        ProductCacheResult localResult = localCache.get(productId);

        // Positive and negative local hits are final.
        // No Redis access is required.
        if (!localResult.isMiss()) {

            return localResult;
        }

        // STEP 2: Fall back to distributed cache.
        ProductCacheResult distributedResult = distributedCache.get(productId);

        // STEP 3: Promote L2 result into L1.
        switch (distributedResult.status()) {

            case HIT -> localCache.put(distributedResult.product());

            case NOT_FOUND -> localCache.putNotFound(productId);

            // Never store MISS in local cache.
            case MISS -> {
                // Both cache levels missed.
                // ProductQueryService will load PostgreSQL.
            }
        }

        return distributedResult;
    }

    /**
     * Populate both cache levels after a successful DB read.
     * <p>
     * Write distributed cache first, then local cache.
     * <p>
     * Redis adapter already handles Redis failures
     * using the fail-open strategy.
     */
    @Override
    public void put(ProductResponse product) {

        distributedCache.put(product);

        localCache.put(product);
    }

    /**
     * Populate negative cache in both levels.
     * <p>
     * Each adapter applies its own negative TTL.
     */
    @Override
    public void putNotFound(UUID productId) {

        distributedCache.putNotFound(productId);

        localCache.putNotFound(productId);
    }

    /**
     * Invalidate both cache levels after DB commit.
     * <p>
     * Evict shared Redis first, then local cache.
     * <p>
     * Finally ensures that local invalidation is attempted
     * even when distributed invalidation throws.
     */
    @Override
    public void evict(UUID productId) {

        try {

            distributedCache.evict(productId);

        } finally {

            localCache.evict(productId);
        }
    }
}
