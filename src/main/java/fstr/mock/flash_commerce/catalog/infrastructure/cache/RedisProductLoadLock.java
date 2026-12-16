package fstr.mock.flash_commerce.catalog.infrastructure.cache;

import fstr.mock.flash_commerce.catalog.application.port.out.ProductLoadLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

@Component
public class RedisProductLoadLock implements ProductLoadLock {
    private static final Logger log = LoggerFactory.getLogger(RedisProductLoadLock.class);
    private static final String PREFIX = "fc:catalog:product:load-lock:v1:";
    private static final Duration LEASE = Duration.ofSeconds(10);

    // Atomic compare-and-delete prevents an expired owner deleting a new owner's lock.
    private static final DefaultRedisScript<Long> RELEASE = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then " +
            "return redis.call('del', KEYS[1]) else return 0 end", Long.class);

    private final StringRedisTemplate redis;

    public RedisProductLoadLock(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public Result tryAcquire(UUID productId, String token) {
        try {
            // SET NX with expiration is one atomic Redis operation.
            Boolean acquired = redis.opsForValue().setIfAbsent(PREFIX + productId, token, LEASE);
            if (acquired == null) return Result.UNAVAILABLE;
            return acquired ? Result.ACQUIRED : Result.BUSY;
        } catch (DataAccessException ex) {
            log.warn("Product load lock unavailable: {}, reason={}", productId, ex.getMessage());
            return Result.UNAVAILABLE;
        }
    }

    @Override
    public void release(UUID productId, String token) {
        try {
            redis.execute(RELEASE, List.of(PREFIX + productId), token);
        } catch (DataAccessException ex) {
            // Lease expiration eventually removes the lock; reads remain available.
            log.warn("Product load lock release failed: {}, reason={}", productId, ex.getMessage());
        }
    }
}
