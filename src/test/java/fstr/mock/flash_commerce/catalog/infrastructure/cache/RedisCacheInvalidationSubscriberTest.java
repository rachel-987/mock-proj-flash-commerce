package fstr.mock.flash_commerce.catalog.infrastructure.cache;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import org.springframework.data.redis.connection.Message;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for distributed cache invalidation
 * message handling.
 */
@ExtendWith(MockitoExtension.class)
class RedisCacheInvalidationSubscriberTest {

    @Mock
    private CaffeineProductCacheAdapter localCache;

    @Mock
    private Message message;

    private RedisCacheInvalidationSubscriber subscriber;

    private UUID productId;

    @BeforeEach
    void setUp() {

        productId = UUID.randomUUID();

        subscriber = new RedisCacheInvalidationSubscriber(localCache);
    }

    /**
     * TC01 - A valid product UUID must trigger
     * local cache invalidation.
     */
    @Test
    void shouldInvalidateLocalCacheForValidMessage() {

        when(message.getBody()).thenReturn(productId.toString().getBytes(StandardCharsets.UTF_8));

        subscriber.onMessage(message, null);

        verify(localCache).evict(productId);
    }

    /**
     * TC02 - Ignore malformed messages.
     */
    @Test
    void shouldIgnoreInvalidProductId() {

        when(message.getBody()).thenReturn("INVALID_UUID".getBytes(StandardCharsets.UTF_8));

        assertDoesNotThrow(() -> subscriber.onMessage(message, null));

        verifyNoInteractions(localCache);
    }

    /**
     * TC03 - Ignore empty message bodies.
     */
    @Test
    void shouldIgnoreEmptyMessage() {

        when(message.getBody()).thenReturn(new byte[0]);

        assertDoesNotThrow(() -> subscriber.onMessage(message, null));

        verifyNoInteractions(localCache);
    }

    /**
     * TC04 - Repeated invalidation messages
     * may safely trigger repeated eviction.
     */
    @Test
    void shouldHandleDuplicateInvalidationMessages() {

        when(message.getBody()).thenReturn(productId.toString().getBytes(StandardCharsets.UTF_8));

        subscriber.onMessage(message, null);
        subscriber.onMessage(message, null);

        verify(localCache, times(2)).evict(productId);
    }
}