package fstr.mock.flash_commerce.catalog.cache;

import fstr.mock.flash_commerce.catalog.dto.ProductResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

@Component
public class RedisProductCacheAdapter implements ProductCache {

    private static final Logger log =
            LoggerFactory.getLogger(
                    RedisProductCacheAdapter.class
            );

    private static final String KEY_PREFIX =
            "fc:catalog:product:v1:";

    private final StringRedisTemplate redisTemplate;

    private final JsonMapper jsonMapper;

    private final Duration ttl;

    public RedisProductCacheAdapter(
            StringRedisTemplate redisTemplate,
            JsonMapper jsonMapper,

            @Value("${app.cache.product.ttl:5m}")
            Duration ttl
    ) {

        this.redisTemplate = redisTemplate;
        this.jsonMapper = jsonMapper;
        this.ttl = ttl;
    }

    @Override
    public Optional<ProductResponse> get(UUID productId) {

        String key = buildKey(productId);

        try {

            String json = redisTemplate
                    .opsForValue()
                    .get(key);

            if (json == null) {

                log.debug("Product cache MISS: {}", productId);

                return Optional.empty();
            }

            ProductResponse product =
                    jsonMapper.readValue(
                            json,
                            ProductResponse.class
                    );

            if (product == null
                    || !productId.equals(product.id())) {

                log.warn("Invalid cached product: {}", productId);

                return Optional.empty();
            }

            log.debug("Product cache HIT: {}", productId);

            return Optional.of(product);

        } catch (DataAccessException | JacksonException ex) {

            log.warn(
                    "Failed to read product cache: {}, reason={}",
                    productId,
                    ex.getMessage()
            );

            return Optional.empty();
        }
    }

    @Override
    public void put(ProductResponse product) {

        String key = buildKey(product.id());

        try {

            String json =
                    jsonMapper.writeValueAsString(product);

            redisTemplate.opsForValue().set(
                    key,
                    json,
                    ttl
            );

            log.debug(
                    "Product cache populated: {}",
                    product.id()
            );

        } catch (DataAccessException | JacksonException ex) {

            log.warn(
                    "Failed to write product cache: {}, reason={}",
                    product.id(),
                    ex.getMessage()
            );
        }
    }

    @Override
    public void evict(UUID productId) {

        String key = buildKey(productId);

        try {

            redisTemplate.delete(key);

            log.debug(
                    "Product cache eviction requested: {}",
                    productId
            );

        } catch (DataAccessException ex) {

            log.warn(
                    "Failed to evict product cache: {}, reason={}",
                    productId,
                    ex.getMessage()
            );
        }
    }

    private String buildKey(UUID productId) {

        return KEY_PREFIX + productId;
    }
}