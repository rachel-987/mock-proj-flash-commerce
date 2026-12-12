package fstr.mock.flash_commerce.inventory.integration;

import fstr.mock.flash_commerce.catalog.dto.CreateProductRequest;
import fstr.mock.flash_commerce.catalog.dto.ProductResponse;
import fstr.mock.flash_commerce.catalog.service.ProductService;

import fstr.mock.flash_commerce.inventory.dto.CreateInventoryRequest;
import fstr.mock.flash_commerce.inventory.dto.InventoryResponse;
import fstr.mock.flash_commerce.inventory.service.InventoryService;

import fstr.mock.flash_commerce.shared.exception.BusinessException;
import fstr.mock.flash_commerce.shared.exception.ErrorCode;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
        "spring.jpa.show-sql=false",
        "spring.jpa.hibernate.ddl-auto=update",
        "logging.level.org.hibernate.SQL=OFF"
})
class InventoryConcurrencyTest {
    @Autowired
    private ProductService productService;

    @Autowired
    private InventoryService inventoryService;

    @Test
    void shouldNotOversellWhenCustomersReserveConcurrently()
            throws InterruptedException {

        int initialStock = 100;
        int totalCustomers = 1000;
        int threadPoolSize = 50;

        // 1. Create product
        UUID productId = createProduct();

        // 2. Create inventory
        inventoryService.create(
                new CreateInventoryRequest(
                        productId,
                        initialStock
                )
        );

        // 3. Create thread pool
        ExecutorService executor =
                Executors.newFixedThreadPool(threadPoolSize);

        CountDownLatch startLatch =
                new CountDownLatch(1);

        CountDownLatch doneLatch =
                new CountDownLatch(totalCustomers);

        AtomicInteger success = new AtomicInteger();

        AtomicInteger insufficientStock = new AtomicInteger();

        AtomicInteger errors = new AtomicInteger();

        ConcurrentLinkedQueue<Exception> errorDetails =
                new ConcurrentLinkedQueue<>();

        long startTime = System.nanoTime();

        try {

            // 4. Submit concurrent tasks
            for (int i = 0; i < totalCustomers; i++) {

                executor.submit(() -> {

                    try {

                        startLatch.await();

                        inventoryService.reserve(
                                productId,
                                1
                        );

                        success.incrementAndGet();

                    } catch (BusinessException ex) {

                        if (ex.getErrorCode()
                                == ErrorCode.INSUFFICIENT_STOCK) {

                            insufficientStock.incrementAndGet();

                        } else {

                            errors.incrementAndGet();
                            errorDetails.add(ex);
                        }

                    } catch (InterruptedException ex) {

                        Thread.currentThread().interrupt();

                        errors.incrementAndGet();
                        errorDetails.add(ex);

                    } catch (Exception ex) {

                        errors.incrementAndGet();
                        errorDetails.add(ex);

                    } finally {

                        doneLatch.countDown();
                    }
                });
            }

            // 5. Start workers
            startLatch.countDown();

            // 6. Wait for completion
            boolean completed = doneLatch.await(
                    60,
                    TimeUnit.SECONDS
            );

            assertTrue(
                    completed,
                    "Concurrent test timed out"
            );

        } finally {

            executor.shutdownNow();

            executor.awaitTermination(
                    10,
                    TimeUnit.SECONDS
            );
        }

        // 7. Read final inventory
        InventoryResponse result =
                inventoryService.getByProductId(productId);

        long duration = TimeUnit.NANOSECONDS.toMillis(
                System.nanoTime() - startTime
        );

        long overselling = Math.max(
                0,
                success.get() - initialStock
        );

        long lostUpdate =
                success.get() - result.reservedStock();

        // 8. Print results
        System.out.println("""

                ========================================
                    INVENTORY CONCURRENCY TEST
                ========================================
                """);

        System.out.println(
                "Initial stock     : " + initialStock
        );

        System.out.println(
                "Total customers   : " + totalCustomers
        );

        System.out.println(
                "Success           : " + success.get()
        );

        System.out.println(
                "Insufficient stock: " + insufficientStock.get()
        );

        System.out.println(
                "System errors     : " + errors.get()
        );

        System.out.println(
                "DB total stock    : " + result.totalStock()
        );

        System.out.println(
                "DB reserved stock : " + result.reservedStock()
        );

        System.out.println(
                "DB available stock: " + result.availableStock()
        );

        System.out.println(
                "Overselling       : " + overselling
        );

        System.out.println(
                "Lost update       : " + lostUpdate
        );

        System.out.println(
                "Duration          : " + duration + " ms"
        );

        System.out.println(
                "========================================"
        );

        errorDetails.stream()
                .limit(5)
                .forEach(ex -> ex.printStackTrace(System.out));

        // 9. Verify business invariants
        assertAll(
                "Inventory concurrency invariants",

                () -> assertEquals(
                        totalCustomers,
                        success.get()
                                + insufficientStock.get()
                                + errors.get(),
                        "Some requests were not counted"
                ),

                () -> assertEquals(
                        0,
                        errors.get(),
                        "Unexpected system errors"
                ),

                () -> assertTrue(
                        success.get() <= initialStock,
                        "Overselling detected"
                ),

                () -> assertEquals(
                        success.get(),
                        result.reservedStock(),
                        "Lost update detected"
                ),

                () -> assertEquals(
                        initialStock,
                        result.totalStock(),
                        "Total stock must not change"
                ),

                () -> assertEquals(
                        100,
                        success.get(),
                        "Exactly 100 requests should succeed"
                ),

                () -> assertEquals(
                        900,
                        insufficientStock.get(),
                        "Exactly 900 requests should be rejected"
                ),

                () -> assertEquals(
                        0,
                        result.availableStock(),
                        "Available stock must be zero"
                )
        );
    }

    private UUID createProduct() {

        String sku = "TEST-" + UUID.randomUUID();

        CreateProductRequest request =
                new CreateProductRequest(
                        sku,
                        "Concurrency Test Product",
                        "Product for concurrent inventory test",
                        new BigDecimal("100000")
                );

        ProductResponse product =
                productService.create(request);

        return product.id();
    }
}