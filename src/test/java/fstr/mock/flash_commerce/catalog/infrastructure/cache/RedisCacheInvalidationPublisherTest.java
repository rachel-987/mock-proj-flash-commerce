package fstr.mock.flash_commerce.catalog.infrastructure.cache;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for the Redis Pub/Sub publisher.
 */
@ExtendWith(MockitoExtension.class)
class RedisCacheInvalidationPublisherTest {

    private static final String CHANNEL = "fc:catalog:product:invalidation:v1";

    @Mock
    private StringRedisTemplate redisTemplate;

    private RedisCacheInvalidationPublisher publisher;

    private UUID productId;

    @BeforeEach
    void setUp() {

        productId = UUID.randomUUID();

        publisher = new RedisCacheInvalidationPublisher(redisTemplate, CHANNEL, true);
    }

    /**
     * TC01 - Publish the correct product ID
     * to the configured channel.
     */
    @Test
    void shouldPublishProductIdToRedisChannel() {

        when(redisTemplate.convertAndSend(CHANNEL, productId.toString())).thenReturn(3L);

        publisher.publish(productId);

        verify(redisTemplate).convertAndSend(CHANNEL, productId.toString());
    }

    /**
     * TC02 - Publishing with no active subscribers
     * is not an application failure.
     */
    @Test
    void shouldAllowPublishingWithoutSubscribers() {

        when(redisTemplate.convertAndSend(CHANNEL, productId.toString())).thenReturn(0L);

        assertDoesNotThrow(() -> publisher.publish(productId));

        verify(redisTemplate).convertAndSend(CHANNEL, productId.toString());
    }

    /**
     * TC03 - Redis connection failure must not
     * propagate to the application.
     */
    @Test
    void shouldFailOpenWhenRedisPublishingFails() {

        when(redisTemplate.convertAndSend(CHANNEL, productId.toString())).thenThrow(new RedisConnectionFailureException("Redis unavailable"));

        assertDoesNotThrow(() -> publisher.publish(productId));

        verify(redisTemplate).convertAndSend(CHANNEL, productId.toString());
    }

    /**
     * TC04 - Disabled invalidation must not
     * access Redis.
     */
    @Test
    void shouldSkipPublishingWhenDisabled() {

        RedisCacheInvalidationPublisher disabledPublisher = new RedisCacheInvalidationPublisher(redisTemplate, CHANNEL, false);

        disabledPublisher.publish(productId);

        verifyNoInteractions(redisTemplate);
    }
}