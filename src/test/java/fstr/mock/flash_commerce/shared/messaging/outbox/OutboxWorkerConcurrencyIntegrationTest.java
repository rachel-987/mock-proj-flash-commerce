package fstr.mock.flash_commerce.shared.messaging.outbox;

import fstr.mock.flash_commerce.shared.messaging.application.event.EventEnvelope;
import fstr.mock.flash_commerce.shared.messaging.outbox.domain.model.OutboxClaim;
import fstr.mock.flash_commerce.shared.messaging.outbox.domain.model.OutboxEvent;
import fstr.mock.flash_commerce.shared.messaging.outbox.domain.model.OutboxStatus;
import fstr.mock.flash_commerce.shared.messaging.outbox.application.port.out.OutboxRepository;
import fstr.mock.flash_commerce.shared.messaging.outbox.application.port.out.OutboxWorkerRepository;
import fstr.mock.flash_commerce.shared.messaging.outbox.application.service.OutboxService;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import org.springframework.jdbc.core.JdbcTemplate;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Concurrency integration tests for the transactional outbox.
 * <p>
 * These tests verify database coordination between multiple
 * publishing workers using real PostgreSQL transactions.
 * <p>
 * Main guarantees under test:
 * <p>
 * 1. Exclusive ownership during event claiming.
 * 2. Non-blocking row selection using SKIP LOCKED.
 * 3. Safe concurrent publication-state transitions.
 * 4. Expired worker lease recovery.
 * 5. Stale worker ownership protection.
 * 6. Retry-budget enforcement during crash recovery.
 * <p>
 * Kafka publication is intentionally excluded.
 * Successful broker acknowledgments are simulated by
 * directly invoking markPublished().
 * <p>
 * Actual Kafka delivery reliability will be verified
 * in the next end-to-end integration testing lesson.
 */
@SpringBootTest(properties = {"app.messaging.kafka.enabled=false", "app.messaging.outbox.enabled=false", "app.scheduling.enabled=false", "app.cache.product.invalidation.enabled=false", "spring.jpa.show-sql=false", "logging.level.org.hibernate.SQL=OFF"})
class OutboxWorkerConcurrencyIntegrationTest {

    // =====================================================
    // TEST CONSTANTS
    // =====================================================

    private static final Duration LEASE = Duration.ofSeconds(90);

    private static final int MAX_ATTEMPTS = 5;

    // =====================================================
    // REAL SPRING BEANS
    // =====================================================

    @Autowired
    private OutboxService outboxService;

    @Autowired
    private OutboxRepository outboxRepository;

    @Autowired
    private OutboxWorkerRepository workerRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private TransactionTemplate transactionTemplate;

    /**
     * Each test owns a unique destination.
     * <p>
     * This prevents workers from claiming unrelated
     * business events from the shared local database.
     */
    private String destination;

    // =====================================================
    // TEST LIFECYCLE
    // =====================================================

    @BeforeEach
    void setUp() {

        transactionTemplate = new TransactionTemplate(transactionManager);

        destination = "flashcommerce.test.outbox.concurrent." + UUID.randomUUID();
    }

    @AfterEach
    void tearDown() {

        // Delete only records belonging to this test.
        // Never truncate the shared outbox table.
        jdbcTemplate.update("""
                DELETE FROM outbox_events
                WHERE destination = ?
                """, destination);
    }

    // =====================================================
    // FIXTURE HELPERS
    // =====================================================

    /**
     * Persist one new pending event.
     * <p>
     * OutboxService requires an existing transaction,
     * therefore fixture creation uses TransactionTemplate.
     */
    private UUID enqueueEvent() {

        return enqueueEvents(1).getFirst();
    }

    /**
     * Create multiple events in a single local transaction.
     * <p>
     * Fixture creation is intentionally excluded from
     * the concurrent processing duration.
     */
    private List<UUID> enqueueEvents(int count) {

        List<UUID> eventIds = new ArrayList<>(count);

        transactionTemplate.executeWithoutResult(status -> {

            for (int i = 0; i < count; i++) {

                var envelope = EventEnvelope.create("TestPaymentSucceeded", UUID.randomUUID().toString(), Map.of("sequence", i, "status", "SUCCEEDED"), Instant.now());

                outboxService.enqueue("Payment", destination, envelope);

                eventIds.add(envelope.eventId());
            }
        });

        return eventIds;
    }

    private OutboxEvent loadEvent(UUID eventId) {

        return outboxRepository.findById(eventId).orElseThrow();
    }

    private long countByStatus(OutboxStatus status) {

        Long count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM outbox_events
                WHERE destination = ?
                  AND status = ?
                """, Long.class, destination, status.name());

        return count == null ? 0L : count;
    }

    private long countAllEvents() {

        Long count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM outbox_events
                WHERE destination = ?
                """, Long.class, destination);

        return count == null ? 0L : count;
    }

    private OutboxClaim claimNext() {

        return workerRepository.claimNext(destination, LEASE, MAX_ATTEMPTS).orElseThrow();
    }

    /**
     * Simulate the passage of time after a worker crash.
     * <p>
     * Waiting for a ninety-second lease would make the
     * integration suite unnecessarily slow.
     * <p>
     * Move the publication timestamps into the past while
     * preserving the domain model's timestamp invariants.
     * <p>
     * This is a test-only database operation.
     */
    private void expireLease(UUID eventId) {

        int updated = jdbcTemplate.update("""
                UPDATE outbox_events
                SET created_at =
                        CURRENT_TIMESTAMP - INTERVAL '3 seconds',
                    updated_at =
                        CURRENT_TIMESTAMP - INTERVAL '2 seconds',
                    next_attempt_at =
                        CURRENT_TIMESTAMP - INTERVAL '3 seconds',
                    locked_until =
                        CURRENT_TIMESTAMP - INTERVAL '1 second',
                    version = version + 1
                WHERE id = ?
                  AND status = 'PROCESSING'
                  AND destination = ?
                """, eventId, destination);

        assertEquals(1, updated, "Expected exactly one processing event");
    }

    /**
     * Ensure background tasks have stopped before
     * test cleanup deletes their database records.
     */
    private void shutdownExecutor(ExecutorService executor) throws InterruptedException {

        executor.shutdownNow();

        assertTrue(executor.awaitTermination(45, TimeUnit.SECONDS), "Worker executor did not terminate");
    }

    // =====================================================
    // TC01 - SINGLE EVENT CONTENTION
    // =====================================================

    /**
     * Twenty workers compete for one pending event.
     * <p>
     * Only one worker may acquire a valid claim.
     * Other workers must receive an empty result.
     * <p>
     * The successful worker does not mark the event as
     * published until every claim operation has completed.
     * This isolates claim ownership from publication state.
     */
    @Test
    void shouldAllowOnlyOneWorkerToClaimSingleEvent() throws Exception {

        UUID eventId = enqueueEvent();

        int workerCount = 20;

        ExecutorService executor = Executors.newFixedThreadPool(workerCount);

        CountDownLatch readySignal = new CountDownLatch(workerCount);

        CountDownLatch startSignal = new CountDownLatch(1);

        AtomicInteger successfulClaims = new AtomicInteger();

        AtomicInteger rejectedClaims = new AtomicInteger();

        Set<UUID> lockTokens = ConcurrentHashMap.newKeySet();

        List<Future<?>> futures = new ArrayList<>();

        try {

            for (int i = 0; i < workerCount; i++) {

                futures.add(executor.submit(() -> {

                    // Wait outside the database
                    // transaction before starting.
                    readySignal.countDown();

                    startSignal.await();

                    var result = workerRepository.claimNext(destination, LEASE, MAX_ATTEMPTS);

                    if (result.isPresent()) {

                        OutboxClaim claim = result.get();

                        assertEquals(eventId, claim.eventId());

                        successfulClaims.incrementAndGet();

                        lockTokens.add(claim.lockToken());

                    } else {

                        rejectedClaims.incrementAndGet();
                    }

                    return null;
                }));
            }

            assertTrue(readySignal.await(10, TimeUnit.SECONDS));

            // Release every Java worker simultaneously.
            startSignal.countDown();

            // Future.get propagates assertion failures and
            // unexpected worker exceptions to the test thread.
            for (Future<?> future : futures) {

                future.get(60, TimeUnit.SECONDS);
            }

        } finally {

            startSignal.countDown();

            shutdownExecutor(executor);
        }

        assertEquals(1, successfulClaims.get());

        assertEquals(19, rejectedClaims.get());

        assertEquals(1, lockTokens.size());

        var event = loadEvent(eventId);

        assertEquals(OutboxStatus.PROCESSING, event.getStatus());

        assertEquals(1, event.getAttemptCount());

        assertEquals(Long.valueOf(1L), event.getVersion());

        assertTrue(lockTokens.contains(event.getLockToken()));

        System.out.printf("""
                
                ========================================
                    OUTBOX SINGLE EVENT CONTENTION
                ========================================
                Concurrent workers : %d
                Available events   : 1
                Successful claims  : %d
                Rejected claims    : %d
                Unique lock tokens : %d
                Final status       : %s
                Attempt count      : %d
                Duplicate claims   : 0
                ========================================
                %n""", workerCount, successfulClaims.get(), rejectedClaims.get(), lockTokens.size(), event.getStatus(), event.getAttemptCount());
    }

    // =====================================================
    // SHARED CONCURRENT PROCESSING HELPER
    // =====================================================

    /**
     * Process a fixed queue using multiple worker threads.
     * <p>
     * Each worker repeatedly:
     * <p>
     * TX3:
     * Claim one event and commit.
     * <p>
     * OUTSIDE TRANSACTION:
     * Simulate a successful Kafka acknowledgment.
     * <p>
     * TX4:
     * Mark the event as published and commit.
     * <p>
     * No outer transaction surrounds the worker loop.
     * This avoids holding one connection while attempting
     * to acquire another connection for REQUIRES_NEW.
     */
    private void verifyConcurrentProcessing(int eventCount, int workerCount) throws Exception {

        List<UUID> expectedEventIds = enqueueEvents(eventCount);

        assertEquals(eventCount, countByStatus(OutboxStatus.PENDING));

        ExecutorService executor = Executors.newFixedThreadPool(workerCount);

        CountDownLatch readySignal = new CountDownLatch(workerCount);

        CountDownLatch startSignal = new CountDownLatch(1);

        Set<UUID> claimedEventIds = ConcurrentHashMap.newKeySet();

        Set<UUID> publishedEventIds = ConcurrentHashMap.newKeySet();

        AtomicInteger totalClaims = new AtomicInteger();

        AtomicInteger duplicateClaims = new AtomicInteger();

        AtomicInteger publicationFailures = new AtomicInteger();

        Map<Integer, Integer> workerDistribution = new ConcurrentHashMap<>();

        List<Future<?>> futures = new ArrayList<>();

        long startedAt = 0L;

        try {

            for (int i = 0; i < workerCount; i++) {

                final int workerId = i + 1;

                futures.add(executor.submit(() -> {

                    readySignal.countDown();

                    startSignal.await();

                    int processedByWorker = 0;

                    // Stop when every original event
                    // has been successfully completed.
                    while (publishedEventIds.size() < eventCount) {

                        if (Thread.currentThread().isInterrupted()) {

                            break;
                        }

                        var optionalClaim = workerRepository.claimNext(destination, LEASE, MAX_ATTEMPTS);

                        if (optionalClaim.isEmpty()) {

                            // An empty claim does not always
                            // mean the queue is permanently
                            // empty. Other workers may hold
                            // short-lived row locks.
                            //
                            // Wait outside any transaction
                            // and retry until all events
                            // have been completed.
                            Thread.sleep(10L);

                            continue;
                        }

                        var claim = optionalClaim.get();

                        totalClaims.incrementAndGet();

                        // ConcurrentHashMap-backed sets
                        // provide atomic duplicate detection.
                        boolean firstClaim = claimedEventIds.add(claim.eventId());

                        if (!firstClaim) {

                            duplicateClaims.incrementAndGet();

                            throw new AssertionError("Duplicate claim: " + claim.eventId());
                        }

                        // Simulate a successful Kafka
                        // acknowledgment. No real broker
                        // send is performed in this test.
                        boolean published = workerRepository.markPublished(claim.eventId(), claim.lockToken());

                        if (!published) {

                            publicationFailures.incrementAndGet();

                            throw new AssertionError("Publication state update failed: " + claim.eventId());
                        }

                        assertTrue(publishedEventIds.add(claim.eventId()), "Duplicate publication-state completion");

                        processedByWorker++;
                    }

                    workerDistribution.put(workerId, processedByWorker);

                    return null;
                }));
            }

            assertTrue(readySignal.await(10, TimeUnit.SECONDS));

            // Exclude event creation and worker startup
            // from the measured processing duration.
            startedAt = System.nanoTime();

            startSignal.countDown();

            // Use one shared deadline for the entire batch
            // instead of allowing every future to consume
            // an independent full timeout.
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);

            for (Future<?> future : futures) {

                long remaining = deadline - System.nanoTime();

                assertTrue(remaining > 0, "Concurrent processing deadline exceeded");

                future.get(remaining, TimeUnit.NANOSECONDS);
            }

        } finally {

            startSignal.countDown();

            shutdownExecutor(executor);
        }

        double elapsedMs = (System.nanoTime() - startedAt) / 1_000_000.0;

        double throughput = eventCount / (elapsedMs / 1000.0);

        // Verify every original event identity was claimed.
        assertEquals(Set.copyOf(expectedEventIds), claimedEventIds);

        // Verify no event disappeared during processing.
        assertEquals(Set.copyOf(expectedEventIds), publishedEventIds);

        assertEquals(eventCount, totalClaims.get());

        assertEquals(0, duplicateClaims.get());

        assertEquals(0, publicationFailures.get());

        // Verify persisted database state independently
        // from the in-memory worker statistics.
        assertEquals(eventCount, countAllEvents());

        assertEquals(eventCount, countByStatus(OutboxStatus.PUBLISHED));

        assertEquals(0L, countByStatus(OutboxStatus.PENDING));

        assertEquals(0L, countByStatus(OutboxStatus.PROCESSING));

        assertEquals(0L, countByStatus(OutboxStatus.FAILED));

        // Every event should have exactly one successful
        // claim and two publication-state transitions.
        Long invalidStateCount = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM outbox_events
                WHERE destination = ?
                  AND (
                      attempt_count <> 1
                      OR version <> 2
                      OR lock_token IS NOT NULL
                      OR locked_until IS NOT NULL
                      OR published_at IS NULL
                  )
                """, Long.class, destination);

        assertEquals(0L, invalidStateCount.longValue());

        int distributedTotal = workerDistribution.values().stream().mapToInt(Integer::intValue).sum();

        assertEquals(eventCount, distributedTotal);

        System.out.printf("""
                
                ========================================
                    CONCURRENT OUTBOX PROCESSING
                ========================================
                Initial events       : %d
                Worker threads       : %d
                Total claims         : %d
                Unique claimed IDs   : %d
                Duplicate claims     : %d
                Published events     : %d
                Pending events       : %d
                Processing events    : %d
                Failed events        : %d
                Completion failures  : %d
                Invalid final states : %d
                Duration             : %.2f ms
                Throughput           : %.2f events/sec
                ========================================
                %n""", eventCount, workerCount, totalClaims.get(), claimedEventIds.size(), duplicateClaims.get(), countByStatus(OutboxStatus.PUBLISHED), countByStatus(OutboxStatus.PENDING), countByStatus(OutboxStatus.PROCESSING), countByStatus(OutboxStatus.FAILED), publicationFailures.get(), invalidStateCount, elapsedMs, throughput);

        System.out.println("WORKER DISTRIBUTION");

        workerDistribution.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> System.out.printf("Worker %02d : %d events%n", entry.getKey(), entry.getValue()));

        System.out.println("========================================");
    }

    // =====================================================
    // TC02 - 100 EVENTS, 10 WORKERS
    // =====================================================

    @Test
    void shouldProcess100EventsWith10Workers() throws Exception {

        verifyConcurrentProcessing(100, 10);
    }

    // =====================================================
    // TC03 - 1000 EVENTS, 20 WORKERS
    // =====================================================

    @Test
    void shouldProcess1000EventsWith20Workers() throws Exception {

        verifyConcurrentProcessing(1000, 20);
    }

    // =====================================================
    // TC04 - REAL ROW LOCK CONTENTION
    // =====================================================

    /**
     * Verify SKIP LOCKED against a real PostgreSQL row lock.
     * <p>
     * Worker A holds an open transaction and locks Event A.
     * <p>
     * Worker B must claim Event B before Worker A releases
     * its database row lock.
     * <p>
     * This test specifically distinguishes SKIP LOCKED
     * from an ordinary blocking FOR UPDATE query.
     */
    @Test
    void shouldSkipLockedEventAndClaimNextAvailableEvent() throws Exception {

        List<UUID> eventIds = enqueueEvents(2);

        UUID firstEventId = eventIds.get(0);

        UUID secondEventId = eventIds.get(1);

        // Ensure the first event is always the oldest
        // candidate according to the worker's ORDER BY.
        jdbcTemplate.update("""
                UPDATE outbox_events
                SET created_at =
                        CURRENT_TIMESTAMP - INTERVAL '2 seconds'
                WHERE id = ?
                  AND destination = ?
                """, firstEventId, destination);

        ExecutorService executor = Executors.newFixedThreadPool(2);

        CountDownLatch rowLocked = new CountDownLatch(1);

        CountDownLatch releaseLock = new CountDownLatch(1);

        try {

            Future<?> lockingWorker = executor.submit(() -> {

                transactionTemplate.executeWithoutResult(status -> {

                    // Acquire and retain a real
                    // PostgreSQL row-level lock.
                    UUID lockedId = jdbcTemplate.queryForObject("""
                            SELECT id
                            FROM outbox_events
                            WHERE id = ?
                            FOR UPDATE
                            """, UUID.class, firstEventId);

                    assertEquals(firstEventId, lockedId);

                    rowLocked.countDown();

                    try {

                        boolean released = releaseLock.await(30, TimeUnit.SECONDS);

                        assertTrue(released, "Row lock release timed out");

                    } catch (InterruptedException ex) {

                        Thread.currentThread().interrupt();

                        throw new IllegalStateException("Locking worker interrupted", ex);
                    }

                    // The row lock is released
                    // when this transaction commits.
                });

                return null;
            });

            assertTrue(rowLocked.await(10, TimeUnit.SECONDS), "Worker A failed to acquire row lock");

            long startedAt = System.nanoTime();

            Future<OutboxClaim> secondWorker = executor.submit(this::claimNext);

            // Worker A still holds its row lock here.
            // Worker B must finish without waiting for
            // Worker A's transaction to commit.
            OutboxClaim secondClaim = secondWorker.get(10, TimeUnit.SECONDS);

            double elapsedMs = (System.nanoTime() - startedAt) / 1_000_000.0;

            assertEquals(secondEventId, secondClaim.eventId());

            assertFalse(lockingWorker.isDone(), "Worker A must still hold the row lock");

            assertEquals(OutboxStatus.PROCESSING, loadEvent(secondEventId).getStatus());

            // Record completion of the second event while
            // the first event is still locked.
            assertTrue(workerRepository.markPublished(secondClaim.eventId(), secondClaim.lockToken()));

            releaseLock.countDown();

            lockingWorker.get(10, TimeUnit.SECONDS);

            // After the first transaction releases its lock,
            // the previously skipped event becomes claimable.
            var firstClaim = claimNext();

            assertEquals(firstEventId, firstClaim.eventId());

            assertTrue(workerRepository.markPublished(firstClaim.eventId(), firstClaim.lockToken()));

            assertEquals(2L, countByStatus(OutboxStatus.PUBLISHED));

            System.out.printf("""
                    
                    ========================================
                        OUTBOX SKIP LOCKED TEST
                    ========================================
                    Worker A row lock      : ACQUIRED
                    Locked event          : %s
                    Worker B claimed event: %s
                    Locked row skipped    : true
                    Worker A released     : AFTER WORKER B
                    Worker B duration     : %.2f ms
                    Final published events: 2
                    ========================================
                    %n""", firstEventId, secondEventId, elapsedMs);

        } finally {

            // Always release the database lock, even if
            // Worker B fails or an assertion throws.
            releaseLock.countDown();

            shutdownExecutor(executor);
        }
    }

    // =====================================================
    // TC05 - EXPIRED LEASE RECOVERY
    // =====================================================

    @Test
    void shouldRecoverEventAfterWorkerCrash() {

        UUID eventId = enqueueEvent();

        OutboxClaim firstClaim = claimNext();

        // Worker A is considered crashed because it never
        // records success or failure after claiming.
        assertEquals(OutboxStatus.PROCESSING, loadEvent(eventId).getStatus());

        // Another worker cannot reclaim the event while
        // the original worker lease remains active.
        assertTrue(workerRepository.claimNext(destination, LEASE, MAX_ATTEMPTS).isEmpty());

        // Simulate lease expiration without a long sleep.
        expireLease(eventId);

        OutboxClaim recoveredClaim = claimNext();

        assertEquals(firstClaim.eventId(), recoveredClaim.eventId());

        assertNotEquals(firstClaim.lockToken(), recoveredClaim.lockToken());

        assertEquals(2, recoveredClaim.attemptCount());

        assertTrue(recoveredClaim.lockedUntil().isAfter(firstClaim.lockedUntil()));

        assertTrue(workerRepository.markPublished(recoveredClaim.eventId(), recoveredClaim.lockToken()));

        var event = loadEvent(eventId);

        assertEquals(OutboxStatus.PUBLISHED, event.getStatus());

        assertEquals(2, event.getAttemptCount());

        assertNull(event.getLockToken());

        assertNull(event.getLockedUntil());

        System.out.println("""
                
                ========================================
                    OUTBOX WORKER CRASH RECOVERY
                ========================================
                Initial worker       : CLAIMED
                Initial worker crash : SIMULATED
                Active lease reclaim : REJECTED
                Expired lease reclaim: SUCCESS
                Publication attempts : 2
                New ownership token  : true
                Final status         : PUBLISHED
                Event lost           : false
                ========================================
                """);
    }

    // =====================================================
    // TC06 - STALE SUCCESS UPDATE
    // =====================================================

    @Test
    void shouldRejectStaleWorkerSuccessUpdate() {

        UUID eventId = enqueueEvent();

        OutboxClaim oldClaim = claimNext();

        expireLease(eventId);

        OutboxClaim currentClaim = claimNext();

        var before = loadEvent(eventId);

        // Simulate the original worker returning after
        // another worker has acquired ownership.
        boolean staleUpdated = workerRepository.markPublished(eventId, oldClaim.lockToken());

        assertFalse(staleUpdated);

        var after = loadEvent(eventId);

        // A rejected stale update must not change the
        // publication state, ownership or version.
        assertAll(() -> assertEquals(OutboxStatus.PROCESSING, after.getStatus()), () -> assertEquals(currentClaim.lockToken(), after.getLockToken()), () -> assertEquals(before.getVersion(), after.getVersion()), () -> assertNull(after.getPublishedAt()), () -> assertEquals(2, after.getAttemptCount()));

        // Only the current worker may complete the event.
        assertTrue(workerRepository.markPublished(eventId, currentClaim.lockToken()));

        assertEquals(OutboxStatus.PUBLISHED, loadEvent(eventId).getStatus());

        System.out.println("""
                
                ========================================
                    OUTBOX STALE SUCCESS UPDATE
                ========================================
                Old worker update    : REJECTED
                Current owner token  : PRESERVED
                Event version        : UNCHANGED
                Current worker update: SUCCESS
                Final status         : PUBLISHED
                ========================================
                """);
    }

    // =====================================================
    // TC07 - STALE FAILURE UPDATE
    // =====================================================

    /**
     * Stale workers must not schedule retries either.
     * <p>
     * Protecting only markPublished() is insufficient.
     * An old worker could otherwise move a currently
     * processing event back to PENDING or FAILED.
     */
    @Test
    void shouldRejectStaleWorkerFailureUpdate() {

        UUID eventId = enqueueEvent();

        OutboxClaim oldClaim = claimNext();

        expireLease(eventId);

        OutboxClaim currentClaim = claimNext();

        var before = loadEvent(eventId);

        boolean staleFailure = workerRepository.markPublicationFailed(eventId, oldClaim.lockToken(), "STALE_WORKER_FAILURE", Duration.ZERO, MAX_ATTEMPTS);

        assertFalse(staleFailure);

        var after = loadEvent(eventId);

        assertAll(() -> assertEquals(OutboxStatus.PROCESSING, after.getStatus()), () -> assertEquals(currentClaim.lockToken(), after.getLockToken()), () -> assertEquals(before.getVersion(), after.getVersion()), () -> assertEquals(before.getLastError(), after.getLastError()), () -> assertEquals(before.getNextAttemptAt(), after.getNextAttemptAt()));

        assertTrue(workerRepository.markPublished(eventId, currentClaim.lockToken()));

        assertEquals(OutboxStatus.PUBLISHED, loadEvent(eventId).getStatus());

        System.out.println("""
                
                ========================================
                    OUTBOX STALE FAILURE UPDATE
                ========================================
                Stale failure update : REJECTED
                Retry schedule       : UNCHANGED
                Current worker lease : PRESERVED
                Event version        : UNCHANGED
                Final status         : PUBLISHED
                ========================================
                """);
    }

    // =====================================================
    // TC08 - EXHAUSTED EXPIRED LEASE
    // =====================================================

    /**
     * A crashed worker may exhaust its final attempt
     * without explicitly recording a publication failure.
     * <p>
     * Expired PROCESSING records must not remain stuck
     * forever when their attempt budget is exhausted.
     */
    @Test
    void shouldMarkExpiredEventFailedWhenAttemptsExhausted() {

        UUID eventId = enqueueEvent();

        // Use a one-attempt budget to isolate the
        // final-attempt crash recovery behavior.
        int maxAttempts = 1;

        OutboxClaim claim = workerRepository.claimNext(destination, LEASE, maxAttempts).orElseThrow();

        assertEquals(1, claim.attemptCount());

        // Simulate the worker crashing during its last
        // available publication attempt.
        expireLease(eventId);

        var recoveryAttempt = workerRepository.claimNext(destination, LEASE, maxAttempts);

        // claimNext must terminalize the expired event
        // instead of granting another publication attempt.
        assertTrue(recoveryAttempt.isEmpty());

        var event = loadEvent(eventId);

        assertAll(() -> assertEquals(OutboxStatus.FAILED, event.getStatus()), () -> assertEquals(1, event.getAttemptCount()), () -> assertNull(event.getLockToken()), () -> assertNull(event.getLockedUntil()), () -> assertNull(event.getPublishedAt()), () -> assertNotNull(event.getLastError()), () -> assertTrue(event.getLastError().contains("retry budget exhausted")));

        // Even if the old worker returns later, it must
        // not overwrite the terminal publication state.
        assertFalse(workerRepository.markPublished(eventId, claim.lockToken()));

        assertEquals(1L, countAllEvents());

        assertEquals(0L, countByStatus(OutboxStatus.PROCESSING));

        System.out.println("""
                
                ========================================
                    OUTBOX EXPIRED RETRY BUDGET
                ========================================
                Maximum attempts   : 1
                Actual attempts    : 1
                Worker crash       : SIMULATED
                Lease expired      : true
                Further claim      : REJECTED
                Final status       : FAILED
                Stuck events       : 0
                Event retained     : true
                Stale update       : REJECTED
                ========================================
                """);
    }
}
