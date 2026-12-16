package fstr.mock.flash_commerce.catalog.infrastructure.cache;

import fstr.mock.flash_commerce.catalog.application.port.out.ProductCache;

import fstr.mock.flash_commerce.catalog.application.event.ProductChangedEvent;

import org.springframework.stereotype.Component;

import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Invalidate product caches after a successful
 * database transaction commit.
 * <p>
 * Local application:
 * - Evict Redis L2.
 * - Evict Caffeine L1.
 * <p>
 * Remote application instances:
 * - Broadcast a Redis Pub/Sub invalidation message.
 */
@Component
public class ProductCacheInvalidationListener {

    private final ProductCache productCache;

    private final RedisCacheInvalidationPublisher invalidationPublisher;

    public ProductCacheInvalidationListener(ProductCache productCache,

                                            RedisCacheInvalidationPublisher invalidationPublisher) {

        this.productCache = productCache;

        this.invalidationPublisher = invalidationPublisher;
    }

    /**
     * Execute only after the database transaction commits.
     * <p>
     * Rolled-back transactions must not invalidate cache
     * or publish distributed invalidation messages.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void handle(ProductChangedEvent event) {

        // STEP 1:
        // Invalidate Redis and local Caffeine cache.
        productCache.evict(event.productId());

        // STEP 2:
        // Notify all subscribed application instances.
        invalidationPublisher.publish(event.productId());
    }
}