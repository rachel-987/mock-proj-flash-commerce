package fstr.mock.flash_commerce.catalog.infrastructure.cache;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Publish product cache invalidation messages to Redis.
 * <p>
 * Messages contain only the product UUID.
 * <p>
 * Redis Pub/Sub is a best-effort mechanism and does
 * not persist messages for disconnected subscribers.
 */
@Component
public class RedisCacheInvalidationPublisher {

    private static final Logger log = LoggerFactory.getLogger(RedisCacheInvalidationPublisher.class);

    private final StringRedisTemplate redisTemplate;

    private final String channel;

    private final boolean enabled;

    public RedisCacheInvalidationPublisher(StringRedisTemplate redisTemplate,

                                           @Value("${app.cache.product.invalidation.channel:fc:catalog:product:invalidation:v1}") String channel,

                                           @Value("${app.cache.product.invalidation.enabled:true}") boolean enabled) {

        this.redisTemplate = redisTemplate;
        this.channel = channel;
        this.enabled = enabled;
    }

    /**
     * Broadcast a product cache invalidation message.
     */
    public void publish(UUID productId) {

        if (!enabled) {

            return;
        }

        try {

            // Publish the product ID as a UTF-8 string.
            // convertAndSend() ~ Redis CLI: PUBLISH channel message
            Long subscribers = redisTemplate.convertAndSend(channel, productId.toString());

            log.debug("Product cache invalidation published: " + "productId={}, subscribers={}", productId, subscribers);

        } catch (DataAccessException ex) {

            // Cache invalidation is best effort.
            // The database transaction has already committed.
            log.warn("Failed to publish product cache " + "invalidation: productId={}", productId, ex);
        }
    }
}