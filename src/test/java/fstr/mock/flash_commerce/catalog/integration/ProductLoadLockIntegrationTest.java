package fstr.mock.flash_commerce.catalog.integration;

import fstr.mock.flash_commerce.catalog.application.dto.ProductResponse;
import fstr.mock.flash_commerce.catalog.application.port.out.ProductLoadLock;
import fstr.mock.flash_commerce.catalog.application.service.ProductQueryService;
import fstr.mock.flash_commerce.catalog.application.service.ProductService;
import fstr.mock.flash_commerce.catalog.domain.model.Product;
import fstr.mock.flash_commerce.catalog.infrastructure.cache.RedisProductCacheAdapter;
import fstr.mock.flash_commerce.catalog.infrastructure.cache.RedisProductLoadLock;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties = {"app.scheduling.enabled=false"})
class ProductLoadLockIntegrationTest {
    @Autowired private RedisProductLoadLock lock;
    @Autowired private RedisProductCacheAdapter cache;
    @Autowired private StringRedisTemplate redis;

    private String lockKey(UUID id) {
        return "fc:catalog:product:load-lock:v1:" + id;
    }

    @Test
    void onlyOwnerCanReleaseAndLeaseHasExpiration() {
        UUID id = UUID.randomUUID();
        try {
            assertEquals(ProductLoadLock.Result.ACQUIRED, lock.tryAcquire(id, "owner-a"));
            assertEquals(ProductLoadLock.Result.BUSY, lock.tryAcquire(id, "owner-b"));
            Long ttl = redis.getExpire(lockKey(id), TimeUnit.MILLISECONDS);
            assertNotNull(ttl);
            assertTrue(ttl > 0 && ttl <= 10_000);
            lock.release(id, "owner-b");
            assertEquals("owner-a", redis.opsForValue().get(lockKey(id)));
            lock.release(id, "owner-a");
            assertEquals(ProductLoadLock.Result.ACQUIRED, lock.tryAcquire(id, "owner-b"));
            lock.release(id, "owner-a");
            assertEquals("owner-b", redis.opsForValue().get(lockKey(id)));
        } finally {
            redis.delete(lockKey(id));
        }
    }

    @Test
    void expiredOwnerCannotReleaseSuccessor() throws InterruptedException {
        UUID id = UUID.randomUUID();
        try {
            assertEquals(ProductLoadLock.Result.ACQUIRED, lock.tryAcquire(id, "old"));
            // Shorten this test key's actual Redis lease to avoid waiting ten seconds.
            assertEquals(Boolean.TRUE, redis.expire(lockKey(id), Duration.ofMillis(100)));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            ProductLoadLock.Result result;
            do {
                result = lock.tryAcquire(id, "new");
                if (result == ProductLoadLock.Result.ACQUIRED) break;
                assertEquals(ProductLoadLock.Result.BUSY, result);
                Thread.sleep(20);
            } while (System.nanoTime() < deadline);
            assertEquals(ProductLoadLock.Result.ACQUIRED, result);
            lock.release(id, "old");
            assertEquals("new", redis.opsForValue().get(lockKey(id)));
        } finally {
            redis.delete(lockKey(id));
        }
    }

    @Test
    void twoIndependentLoadersShareOneDatabaseLoad() throws Exception {
        UUID id = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-01T00:00:00Z");
        ProductResponse expected = new ProductResponse(id, "LOCK-TEST", "Product", "Test",
                BigDecimal.TEN, Product.Status.ACTIVE, now, now);
        ProductService database = mock(ProductService.class);
        CountDownLatch loading = new CountDownLatch(1);
        CountDownLatch busyObserved = new CountDownLatch(1);
        CountDownLatch finishLoad = new CountDownLatch(1);
        when(database.getById(id)).thenAnswer(invocation -> {
            loading.countDown();
            assertTrue(finishLoad.await(5, TimeUnit.SECONDS));
            return expected;
        });
        ProductLoadLock observedLock = new ProductLoadLock() {
            public Result tryAcquire(UUID productId, String token) {
                Result result = lock.tryAcquire(productId, token);
                if (result == Result.BUSY) busyObserved.countDown();
                return result;
            }
            public void release(UUID productId, String token) { lock.release(productId, token); }
        };
        // Separate service objects have independent in-flight maps; Redis is shared.
        ProductQueryService first = new ProductQueryService(database, cache, lock);
        ProductQueryService second = new ProductQueryService(database, cache, observedLock);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<ProductResponse> a = pool.submit(() -> first.getById(id));
            assertTrue(loading.await(5, TimeUnit.SECONDS));
            Future<ProductResponse> b = pool.submit(() -> second.getById(id));
            assertTrue(busyObserved.await(5, TimeUnit.SECONDS));
            finishLoad.countDown();
            assertEquals(expected, a.get(10, TimeUnit.SECONDS));
            assertEquals(expected, b.get(10, TimeUnit.SECONDS));
            verify(database, times(1)).getById(id);
            assertEquals(Boolean.FALSE, redis.hasKey(lockKey(id)));
        } finally {
            finishLoad.countDown();
            pool.shutdownNow();
            pool.awaitTermination(10, TimeUnit.SECONDS);
            cache.evict(id);
            redis.delete(lockKey(id));
        }
    }
}
