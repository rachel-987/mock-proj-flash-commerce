package fstr.mock.flash_commerce.catalog.cache;

import fstr.mock.flash_commerce.catalog.event.ProductChangedEvent;

import org.springframework.stereotype.Component;

import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class ProductCacheInvalidationListener {

    private final ProductCache productCache;

    public ProductCacheInvalidationListener(
            ProductCache productCache
    ) {

        this.productCache = productCache;
    }

    @TransactionalEventListener(
            phase = TransactionPhase.AFTER_COMMIT
    )
    public void handle(ProductChangedEvent event) {

        productCache.evict(event.productId());
    }
}