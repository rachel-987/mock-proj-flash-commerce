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
import java.util.UUID;

@Component
public class RedisProductCacheAdapter implements ProductCache {

    private static final Logger log = LoggerFactory.getLogger(RedisProductCacheAdapter.class);

    private static final String KEY_PREFIX = "fc:catalog:product:v1:";

    private static final String NOT_FOUND_MARKER = "__NOT_FOUND__";

    private final StringRedisTemplate redisTemplate;

    private final JsonMapper jsonMapper;

    private final Duration ttl;

    private final Duration negativeTtl;

    public RedisProductCacheAdapter(StringRedisTemplate redisTemplate, JsonMapper jsonMapper,

                                    @Value("${app.cache.product.ttl:5m}") Duration ttl,

                                    @Value("${app.cache.product.negative-ttl:30s}") Duration negativeTtl) {

        this.redisTemplate = redisTemplate;
        this.jsonMapper = jsonMapper;
        this.ttl = ttl;
        this.negativeTtl = negativeTtl;
    }

    @Override
    public ProductCacheResult get(UUID productId) {

        String key = buildKey(productId);

        try {

            String value = redisTemplate.opsForValue().get(key);

            // STATE 1: CACHE MISS

            if (value == null) {

                log.debug("Product cache MISS: {}", productId);

                return ProductCacheResult.miss();
            }

            // STATE 2: NEGATIVE CACHE HIT

            if (NOT_FOUND_MARKER.equals(value)) {

                log.debug("Product negative cache HIT: {}", productId);

                return ProductCacheResult.notFound();
            }

            // STATE 3: POSITIVE CACHE HIT

            ProductResponse product = jsonMapper.readValue(value, ProductResponse.class);

            if (product == null || !productId.equals(product.id())) {

                log.warn("Invalid cached product: {}", productId);

                return ProductCacheResult.miss();
            }

            log.debug("Product cache HIT: {}", productId);

            return ProductCacheResult.hit(product);

        } catch (DataAccessException | JacksonException ex) {

            log.warn("Failed to read product cache: {}, reason={}", productId, ex.getMessage());

            return ProductCacheResult.miss();
        }
    }

    @Override
    public void put(ProductResponse product) {

        try {

            String json = jsonMapper.writeValueAsString(product);

            redisTemplate.opsForValue().set(buildKey(product.id()), json, ttl);

            log.debug("Product cache populated: {}", product.id());

        } catch (DataAccessException | JacksonException ex) {

            log.warn("Failed to write product cache: {}, reason={}", product.id(), ex.getMessage());
        }
    }

    @Override
    public void putNotFound(UUID productId) {

        try {

            redisTemplate.opsForValue().set(buildKey(productId), NOT_FOUND_MARKER, negativeTtl);

            log.debug("Product negative cache populated: {}", productId);

        } catch (DataAccessException ex) {

            log.warn("Failed to write negative cache: {}, reason={}", productId, ex.getMessage());
        }
    }

    @Override
    public void evict(UUID productId) {

        try {

            redisTemplate.delete(buildKey(productId));

            log.debug("Product cache eviction requested: {}", productId);

        } catch (DataAccessException ex) {

            log.warn("Failed to evict product cache: {}, reason={}", productId, ex.getMessage());
        }
    }

    private String buildKey(UUID productId) {

        return KEY_PREFIX + productId;
    }
}