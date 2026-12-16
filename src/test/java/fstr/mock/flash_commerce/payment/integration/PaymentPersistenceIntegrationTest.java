package fstr.mock.flash_commerce.payment.integration;

import fstr.mock.flash_commerce.payment.domain.model.Payment;
import fstr.mock.flash_commerce.payment.domain.model.PaymentStatus;
import fstr.mock.flash_commerce.payment.application.port.out.PaymentRepository;
import fstr.mock.flash_commerce.payment.infrastructure.persistence.PaymentJpaRepository;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;

import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.UUID;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Integration tests for Payment persistence.
 * <p>
 * Uses real PostgreSQL and Hibernate.
 * <p>
 * No class-level @Transactional:
 * each repository operation can commit independently.
 * <p>
 * This is necessary for testing stale versions,
 * database constraints and concurrent transactions.
 */
@SpringBootTest(properties = {"app.scheduling.enabled=false", "app.cache.product.invalidation.enabled=false", "spring.jpa.show-sql=false", "logging.level.org.hibernate.SQL=OFF"})
class PaymentPersistenceIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-12-20T04:00:00Z");

    private static final BigDecimal AMOUNT = new BigDecimal("12000000");

    @Autowired
    private PaymentRepository repository;

    @Autowired
    private PaymentJpaRepository jpaRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private TransactionTemplate transactionTemplate;

    private final List<UUID> testPaymentIds = new ArrayList<>();

    // ================================================
    // TEST SETUP AND CLEANUP
    // ================================================

    @BeforeEach
    void setUp() {

        transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @AfterEach
    void tearDown() {

        // Delete only payments belonging to this test.
        // Never delete all payments from the existing DB.
        jpaRepository.deleteAllByIdInBatch(testPaymentIds);

        testPaymentIds.clear();
    }

    /**
     * Create a new aggregate without persisting it.
     * <p>
     * Order IDs are synthetic because this test isolates
     * Payment persistence from the Order module.
     */
    private Payment newPayment() {

        UUID orderId = UUID.randomUUID();

        return newPayment(orderId, "payment:" + orderId);
    }

    private Payment newPayment(UUID orderId, String idempotencyKey) {

        Payment payment = Payment.create(orderId, AMOUNT, idempotencyKey, NOW);

        testPaymentIds.add(payment.getId());

        return payment;
    }

    /**
     * Create and persist a payment.
     */
    private Payment createPayment() {

        return repository.save(newPayment());
    }

    /**
     * Persist a payment in PROCESSING state.
     */
    private Payment createProcessingPayment() {

        Payment payment = createPayment();

        payment.startProcessing(NOW.plusSeconds(1));

        return repository.save(payment);
    }

    /**
     * Persist a successfully completed payment.
     */
    private Payment createSuccessfulPayment(String gatewayTransactionId) {

        Payment payment = createProcessingPayment();

        payment.succeed(gatewayTransactionId, NOW.plusSeconds(2));

        return repository.save(payment);
    }

    // ================================================
    // GROUP 1: BASIC PERSISTENCE
    // ================================================

    /**
     * TC01 - Persist a new payment.
     * <p>
     * Hibernate initializes the version.
     */
    @Test
    void shouldInsertNewPayment() {

        Payment original = newPayment();

        assertNull(original.getVersion());

        Payment saved = repository.save(original);

        assertNotNull(saved.getVersion());

        Payment persisted = repository.findById(saved.getId()).orElseThrow();

        assertAll(() -> assertEquals(original.getId(), persisted.getId()),

                () -> assertEquals(original.getOrderId(), persisted.getOrderId()),

                // Monetary equality ignores scale differences.
                () -> assertEquals(0, AMOUNT.compareTo(persisted.getAmount())),

                () -> assertEquals(PaymentStatus.PENDING, persisted.getStatus()),

                () -> assertEquals(Long.valueOf(0L), persisted.getVersion()),

                () -> assertEquals(NOW, persisted.getCreatedAt()));
    }

    /**
     * TC02 - Find a persisted payment by order ID.
     */
    @Test
    void shouldFindPaymentByOrderId() {

        Payment payment = createPayment();

        Payment found = repository.findByOrderId(payment.getOrderId()).orElseThrow();

        assertEquals(payment.getId(), found.getId());
    }

    /**
     * TC03 - Find an existing payment using
     * the idempotency key.
     */
    @Test
    void shouldFindPaymentByIdempotencyKey() {

        Payment payment = createPayment();

        Payment found = repository.findByIdempotencyKey(payment.getIdempotencyKey()).orElseThrow();

        assertEquals(payment.getId(), found.getId());
    }

    // ================================================
    // GROUP 2: PAYMENT STATE UPDATES
    // ================================================

    /**
     * TC04 - Updating payment state must
     * increment the optimistic locking version.
     */
    @Test
    void shouldUpdatePaymentAndIncrementVersion() {

        Payment payment = createPayment();

        long originalVersion = payment.getVersion();

        payment.startProcessing(NOW.plusSeconds(1));

        Payment updated = repository.save(payment);

        assertTrue(updated.isProcessing());

        assertEquals(originalVersion + 1, updated.getVersion().longValue());

        Payment persisted = repository.findById(updated.getId()).orElseThrow();

        assertTrue(persisted.isProcessing());

        assertEquals(updated.getVersion(), persisted.getVersion());

        System.out.println("""
                
                ========================================
                    PAYMENT VERSION INCREMENT TEST
                ========================================
                Original version : %d
                Updated version  : %d
                Payment status   : %s
                ========================================
                """.formatted(originalVersion, updated.getVersion(), persisted.getStatus()));
    }

    /**
     * TC05 - Persist the complete successful
     * payment state including the gateway reference.
     */
    @Test
    void shouldPersistSuccessfulPayment() {

        String transactionId = "GW-" + UUID.randomUUID();

        Payment payment = createSuccessfulPayment(transactionId);

        Payment persisted = repository.findById(payment.getId()).orElseThrow();

        assertTrue(persisted.isSucceeded());

        assertEquals(transactionId, persisted.getGatewayTransactionId());

        assertNull(persisted.getFailureReason());

        assertEquals(Long.valueOf(2L), persisted.getVersion());
    }

    /**
     * TC06 - Find a payment using an external
     * gateway transaction reference.
     */
    @Test
    void shouldFindPaymentByGatewayTransactionId() {

        String transactionId = "GW-" + UUID.randomUUID();

        Payment payment = createSuccessfulPayment(transactionId);

        Payment found = repository.findByGatewayTransactionId(transactionId).orElseThrow();

        assertEquals(payment.getId(), found.getId());
    }

    // ================================================
    // GROUP 3: DATABASE UNIQUE CONSTRAINTS
    // ================================================

    /**
     * TC07 - A second payment for the same order
     * must be rejected by PostgreSQL.
     */
    @Test
    void shouldRejectDuplicateOrderId() {

        Payment first = createPayment();

        Payment duplicate = newPayment(first.getOrderId(), "different:" + UUID.randomUUID());

        assertThrows(DataIntegrityViolationException.class, () -> repository.save(duplicate));

        System.out.println("DUPLICATE ORDER ID REJECTED");
    }

    /**
     * TC08 - The same idempotency key must not
     * identify two different payments.
     */
    @Test
    void shouldRejectDuplicateIdempotencyKey() {

        Payment first = createPayment();

        Payment duplicate = newPayment(UUID.randomUUID(), first.getIdempotencyKey());

        assertThrows(DataIntegrityViolationException.class, () -> repository.save(duplicate));

        System.out.println("DUPLICATE IDEMPOTENCY KEY REJECTED");
    }

    /**
     * TC09 - A gateway transaction must not
     * be associated with two different payments.
     */
    @Test
    void shouldRejectDuplicateGatewayTransactionId() {

        String transactionId = "GW-" + UUID.randomUUID();

        createSuccessfulPayment(transactionId);

        Payment duplicate = createProcessingPayment();

        duplicate.succeed(transactionId, NOW.plusSeconds(2));

        assertThrows(DataIntegrityViolationException.class, () -> repository.save(duplicate));

        Payment persisted = repository.findById(duplicate.getId()).orElseThrow();

        // The rejected update must not become durable.
        assertTrue(persisted.isProcessing());

        assertNull(persisted.getGatewayTransactionId());

        System.out.println("DUPLICATE GATEWAY TRANSACTION ID REJECTED");
    }

    /**
     * TC10 - Multiple pending payments may have
     * a null gateway transaction ID.
     */
    @Test
    void shouldAllowMultipleNullGatewayTransactionIds() {

        Payment first = createPayment();

        Payment second = createPayment();

        assertNotEquals(first.getId(), second.getId());

        assertNull(first.getGatewayTransactionId());

        assertNull(second.getGatewayTransactionId());
    }

    // ================================================
    // GROUP 4: OPTIMISTIC LOCKING
    // ================================================

    /**
     * TC11 - An outdated aggregate must not
     * overwrite a newer database version.
     * <p>
     * No actual concurrency is needed to
     * deterministically reproduce a stale version.
     */
    @Test
    void shouldRejectStalePaymentVersion() {

        Payment original = createPayment();

        UUID paymentId = original.getId();

        // Load two independent domain snapshots.
        Payment workerA = repository.findById(paymentId).orElseThrow();

        Payment workerB = repository.findById(paymentId).orElseThrow();

        assertEquals(workerA.getVersion(), workerB.getVersion());

        // Worker A changes state first.
        workerA.startProcessing(NOW.plusSeconds(1));

        Payment committed = repository.save(workerA);

        // Worker B still holds the old version.
        workerB.startProcessing(NOW.plusSeconds(2));

        assertThrows(OptimisticLockingFailureException.class, () -> repository.save(workerB));

        Payment persisted = repository.findById(paymentId).orElseThrow();

        assertTrue(persisted.isProcessing());

        assertEquals(committed.getVersion(), persisted.getVersion());

        assertEquals(NOW.plusSeconds(1), persisted.getUpdatedAt());

        System.out.println("""
                
                ========================================
                    PAYMENT STALE VERSION TEST
                ========================================
                Worker A version : %d
                Worker B version : %d
                DB version       : %d
                Worker A update  : SUCCESS
                Worker B update  : REJECTED
                ========================================
                """.formatted(workerA.getVersion(), workerB.getVersion(), persisted.getVersion()));
    }

    // ================================================
    // GROUP 5: TRANSACTION ROLLBACK
    // ================================================

    /**
     * TC12 - Flushing an update does not mean
     * that its transaction has committed.
     */
    @Test
    void shouldRollbackPaymentUpdate() {

        Payment original = createPayment();

        UUID paymentId = original.getId();

        transactionTemplate.executeWithoutResult(status -> {

            Payment payment = repository.findById(paymentId).orElseThrow();

            payment.startProcessing(NOW.plusSeconds(1));

            Payment updated = repository.save(payment);

            assertTrue(updated.isProcessing());

            // SQL was flushed but the
            // transaction is still active.
            status.setRollbackOnly();
        });

        Payment persisted = repository.findById(paymentId).orElseThrow();

        assertTrue(persisted.isPending());

        assertEquals(original.getVersion(), persisted.getVersion());

        System.out.println("PAYMENT TRANSACTION ROLLBACK TEST PASSED");
    }

    // ================================================
    // GROUP 6: CONCURRENT PAYMENT CLAIM
    // ================================================

    /**
     * TC13 - 100 concurrent requests attempt
     * to claim the same payment.
     * <p>
     * Only one request may successfully transition
     * and commit PENDING -> PROCESSING.
     * <p>
     * Other requests must either:
     * - observe PROCESSING and skip, or
     * - encounter an optimistic locking conflict.
     * <p>
     * This test does not invoke a real payment gateway.
     */
    @Test
    void shouldAllowOnlyOneConcurrentPaymentClaim() throws Exception {

        Payment initial = createPayment();

        UUID paymentId = initial.getId();

        int requests = 100;

        int threads = 20;

        AtomicInteger successfulClaims = new AtomicInteger();

        AtomicInteger alreadyClaimed = new AtomicInteger();

        AtomicInteger optimisticConflicts = new AtomicInteger();

        AtomicInteger systemErrors = new AtomicInteger();

        Queue<Throwable> failures = new ConcurrentLinkedQueue<>();

        ExecutorService executor = Executors.newFixedThreadPool(threads);

        CountDownLatch ready = new CountDownLatch(threads);

        CountDownLatch start = new CountDownLatch(1);

        List<Future<?>> futures = new ArrayList<>();

        try {

            for (int i = 0; i < requests; i++) {

                futures.add(executor.submit(() -> {

                    ready.countDown();

                    try {

                        start.await();

                        Boolean claimed = transactionTemplate.execute(status -> {

                            Payment payment = repository.findById(paymentId).orElseThrow();

                            // A worker may observe
                            // an already claimed payment.
                            if (!payment.canProcess()) {

                                return false;
                            }

                            payment.startProcessing(NOW.plusSeconds(1));

                            repository.save(payment);

                            return true;
                        });

                        // Count success only after
                        // the transaction has committed.
                        if (Boolean.TRUE.equals(claimed)) {

                            successfulClaims.incrementAndGet();

                        } else {

                            alreadyClaimed.incrementAndGet();
                        }

                    } catch (OptimisticLockingFailureException ex) {

                        optimisticConflicts.incrementAndGet();

                    } catch (InterruptedException ex) {

                        Thread.currentThread().interrupt();

                        systemErrors.incrementAndGet();

                        failures.add(ex);

                    } catch (Exception ex) {

                        systemErrors.incrementAndGet();

                        failures.add(ex);
                    }
                }));
            }

            assertTrue(ready.await(5, TimeUnit.SECONDS));

            long startTime = System.nanoTime();

            start.countDown();

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);

            for (Future<?> future : futures) {

                long remaining = deadline - System.nanoTime();

                assertTrue(remaining > 0, "Concurrency test timed out");

                future.get(remaining, TimeUnit.NANOSECONDS);
            }

            double durationMs = (System.nanoTime() - startTime) / 1_000_000.0;

            Payment persisted = repository.findById(paymentId).orElseThrow();

            int rejected = alreadyClaimed.get() + optimisticConflicts.get();

            System.out.println("""
                    
                    ========================================
                        PAYMENT CONCURRENT CLAIM TEST
                    ========================================
                    Total requests       : %d
                    Threads              : %d
                    Successful claims    : %d
                    Already claimed      : %d
                    Optimistic conflicts : %d
                    Total rejected       : %d
                    System errors        : %d
                    Final payment status : %s
                    Final version        : %d
                    Duration             : %.2f ms
                    ========================================
                    """.formatted(requests, threads, successfulClaims.get(), alreadyClaimed.get(), optimisticConflicts.get(), rejected, systemErrors.get(), persisted.getStatus(), persisted.getVersion(), durationMs));

            failures.forEach(Throwable::printStackTrace);

            assertAll("Payment concurrency invariants",

                    () -> assertEquals(1, successfulClaims.get(), "Only one worker may claim payment"),

                    () -> assertEquals(99, rejected, "Other requests must be rejected"),

                    () -> assertEquals(0, systemErrors.get(), "Unexpected system errors"),

                    () -> assertEquals(PaymentStatus.PROCESSING, persisted.getStatus()),

                    () -> assertEquals(Long.valueOf(1L), persisted.getVersion()));

        } finally {

            start.countDown();

            executor.shutdownNow();

            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }
    }
}
