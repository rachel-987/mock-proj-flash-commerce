package fstr.mock.flash_commerce.catalog.infrastructure.cache;

import fstr.mock.flash_commerce.catalog.application.port.out.ProductCache;

import fstr.mock.flash_commerce.catalog.application.event.ProductChangedEvent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.mockito.InjectMocks;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.UUID;

import static org.mockito.Mockito.*;

/**
 * Unit test for cache invalidation orchestration.
 * <p>
 * Transactional event timing is verified separately
 * in integration tests.
 */
@ExtendWith(MockitoExtension.class)
class ProductCacheInvalidationListenerTest {

    @Mock
    private ProductCache productCache;

    @Mock
    private RedisCacheInvalidationPublisher invalidationPublisher;

    @InjectMocks
    private ProductCacheInvalidationListener listener;

    /**
     * TC01 - Cache eviction must happen before
     * broadcasting the invalidation message.
     */
    @Test
    void shouldEvictCacheBeforePublishingInvalidation() {

        UUID productId = UUID.randomUUID();

        ProductChangedEvent event = new ProductChangedEvent(productId);

        listener.handle(event);

        InOrder order = inOrder(productCache, invalidationPublisher);

        order.verify(productCache).evict(productId);

        order.verify(invalidationPublisher).publish(productId);

        order.verifyNoMoreInteractions();
    }
}