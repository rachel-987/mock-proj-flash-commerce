package fstr.mock.flash_commerce.catalog.infrastructure.cache;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * Configure Redis Pub/Sub listeners for local
 * product cache invalidation.
 *
 * The subscriber is registered only when both
 * local caching and distributed invalidation
 * are enabled.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(
        name = {
                "app.cache.product.local.enabled",
                "app.cache.product.invalidation.enabled"
        },
        havingValue = "true",
        matchIfMissing = true
)
public class RedisCachePubSubConfiguration {

    /**
     * Create the local cache invalidation subscriber.
     */
    @Bean
    public RedisCacheInvalidationSubscriber
    redisCacheInvalidationSubscriber(
            CaffeineProductCacheAdapter localCache
    ) {

        return new RedisCacheInvalidationSubscriber(
                localCache
        );
    }

    /**
     * Register the subscriber with a Redis channel.
     *
     * Spring manages the container lifecycle.
     */
    @Bean
    public RedisMessageListenerContainer
    productCacheRedisMessageListenerContainer(

            RedisConnectionFactory connectionFactory,

            RedisCacheInvalidationSubscriber subscriber,

            @Value("${app.cache.product.invalidation.channel:fc:catalog:product:invalidation:v1}")
            String channel
    ) {

        RedisMessageListenerContainer container =
                new RedisMessageListenerContainer();

        container.setConnectionFactory(
                connectionFactory
        );

        container.addMessageListener(
                subscriber,
                new ChannelTopic(channel)
        );

        return container;
    }
}