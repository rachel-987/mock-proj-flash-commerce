package fstr.mock.flash_commerce.catalog.infrastructure.cache;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Receive distributed product cache invalidation messages.
 *
 * Only the local Caffeine cache is invalidated.
 *
 * This subscriber must never invalidate Redis again
 * or republish the same message.
 */
public class RedisCacheInvalidationSubscriber
        implements MessageListener {

    private static final Logger log =
            LoggerFactory.getLogger(
                    RedisCacheInvalidationSubscriber.class
            );

    private final CaffeineProductCacheAdapter localCache;

    public RedisCacheInvalidationSubscriber(
            CaffeineProductCacheAdapter localCache
    ) {

        this.localCache = localCache;
    }

    /**
     * Called when a message arrives from Redis Pub/Sub.
     */
    @Override
    public void onMessage(
            Message message,
            byte[] pattern
    ) {

        // Deserialize the message body.
        String payload = new String(
                message.getBody(),
                StandardCharsets.UTF_8
        );

        UUID productId;

        try {

            productId = UUID.fromString(payload);

        } catch (IllegalArgumentException ex) {

            // Ignore malformed messages.
            // Do not interrupt listener processing.
            log.warn(
                    "Ignoring invalid product cache "
                            + "invalidation message: {}",
                    payload
            );

            return;
        }

        // IMPORTANT:
        // Only invalidate the local Caffeine cache.
        localCache.evict(productId);

        log.debug(
                "Local product cache invalidated: {}",
                productId
        );
    }
}