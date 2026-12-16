package fstr.mock.flash_commerce.shared.messaging.outbox;

import fstr.mock.flash_commerce.shared.messaging.application.event.EventEnvelope;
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
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Integration tests for PostgreSQL outbox worker operations.
 * <p>
 * The tests use real database transactions, native SQL,
 * row locking and persisted publication state.
 * <p>
 * Kafka is not needed to verify the database-side lifecycle.
 */
@SpringBootTest(properties = {"app.messaging.kafka.enabled=false", "app.messaging.outbox.enabled=false", "app.scheduling.enabled=false", "app.cache.product.invalidation.enabled=false", "spring.jpa.show-sql=false", "logging.level.org.hibernate.SQL=OFF"})
class OutboxWorkerPersistenceIntegrationTest {

    private static final Duration LEASE = Duration.ofSeconds(90);

    private static final int MAX_ATTEMPTS = 5;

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

    private String destination;

    @BeforeEach
    void setUp() {

        transactionTemplate = new TransactionTemplate(transactionManager);

        // Isolate test records from existing business events.
        destination = "flashcommerce.test.outbox." + UUID.randomUUID();
    }

    @AfterEach
    void tearDown() {

        // Delete only events belonging to this test.
        jdbcTemplate.update("""
                DELETE FROM outbox_events
                WHERE destination = ?
                """, destination);
    }

    private UUID enqueueEvent() {

        var envelope = EventEnvelope.create("TestPaymentSucceeded", UUID.randomUUID().toString(), Map.of("status", "SUCCEEDED"), Instant.now());

        transactionTemplate.executeWithoutResult(status -> outboxService.enqueue("Payment", destination, envelope));

        return envelope.eventId();
    }

    @Test
    void shouldClaimPendingEvent() {

        UUID eventId = enqueueEvent();

        var claim = workerRepository.claimNext(destination, LEASE, MAX_ATTEMPTS).orElseThrow();

        var event = outboxRepository.findById(eventId).orElseThrow();

        assertAll(() -> assertEquals(eventId, claim.eventId()), () -> assertEquals(OutboxStatus.PROCESSING, event.getStatus()), () -> assertEquals(1, event.getAttemptCount()), () -> assertEquals(claim.lockToken(), event.getLockToken()), () -> assertEquals(claim.lockedUntil(), event.getLockedUntil()), () -> assertEquals(Long.valueOf(1L), event.getVersion()), () -> assertEquals(event.getPayload(), claim.payload()));

        System.out.println("""
                
                ========================================
                    OUTBOX CLAIM TEST
                ========================================
                Status        : PROCESSING
                Attempt count : 1
                Lock token    : ASSIGNED
                Lease         : ASSIGNED
                Version       : 1
                ========================================
                """);
    }

    @Test
    void shouldNotClaimEventWithActiveLease() {

        enqueueEvent();

        assertTrue(workerRepository.claimNext(destination, LEASE, MAX_ATTEMPTS).isPresent());

        // The first claim has committed, so no database
        // row lock remains. The persisted lease prevents
        // a second worker from claiming the same event.
        assertTrue(workerRepository.claimNext(destination, LEASE, MAX_ATTEMPTS).isEmpty());
    }

    @Test
    void shouldMarkClaimedEventAsPublished() {

        UUID eventId = enqueueEvent();

        var claim = workerRepository.claimNext(destination, LEASE, MAX_ATTEMPTS).orElseThrow();

        assertTrue(workerRepository.markPublished(eventId, claim.lockToken()));

        var event = outboxRepository.findById(eventId).orElseThrow();

        assertAll(() -> assertEquals(OutboxStatus.PUBLISHED, event.getStatus()), () -> assertEquals(1, event.getAttemptCount()), () -> assertNotNull(event.getPublishedAt()), () -> assertNull(event.getLockedUntil()), () -> assertNull(event.getLockToken()), () -> assertEquals(Long.valueOf(2L), event.getVersion()));

        // Published events must never be claimed again
        // during normal polling.
        assertTrue(workerRepository.claimNext(destination, LEASE, MAX_ATTEMPTS).isEmpty());

        System.out.println("""
                
                ========================================
                    OUTBOX PUBLISHED STATE TEST
                ========================================
                Status        : PUBLISHED
                Attempt count : 1
                Published at  : SET
                Lock token    : CLEARED
                Lease         : CLEARED
                Version       : 2
                ========================================
                """);
    }

    @Test
    void shouldRejectIncorrectOwnershipToken() {

        UUID eventId = enqueueEvent();

        var claim = workerRepository.claimNext(destination, LEASE, MAX_ATTEMPTS).orElseThrow();

        // A different token represents a worker that
        // does not own the current claim.
        assertFalse(workerRepository.markPublished(eventId, UUID.randomUUID()));

        var event = outboxRepository.findById(eventId).orElseThrow();

        assertEquals(OutboxStatus.PROCESSING, event.getStatus());

        assertEquals(claim.lockToken(), event.getLockToken());

        assertEquals(Long.valueOf(1L), event.getVersion());
    }

    @Test
    void shouldScheduleRetryAfterFailedPublication() {

        UUID eventId = enqueueEvent();

        var claim = workerRepository.claimNext(destination, LEASE, MAX_ATTEMPTS).orElseThrow();

        assertTrue(workerRepository.markPublicationFailed(eventId, claim.lockToken(), "BROKER_UNAVAILABLE", Duration.ofSeconds(60), MAX_ATTEMPTS));

        var event = outboxRepository.findById(eventId).orElseThrow();

        assertAll(() -> assertEquals(OutboxStatus.PENDING, event.getStatus()), () -> assertEquals(1, event.getAttemptCount()), () -> assertEquals("BROKER_UNAVAILABLE", event.getLastError()), () -> assertNull(event.getLockToken()), () -> assertNull(event.getLockedUntil()), () -> assertEquals(event.getUpdatedAt().plusSeconds(60), event.getNextAttemptAt()));

        // The event is pending but not ready for retry.
        assertTrue(workerRepository.claimNext(destination, LEASE, MAX_ATTEMPTS).isEmpty());

        System.out.println("""
                
                ========================================
                    OUTBOX RETRY SCHEDULING TEST
                ========================================
                Status          : PENDING
                Attempt count   : 1
                Retry delay     : 60 seconds
                Immediate claim : REJECTED
                Last error      : BROKER_UNAVAILABLE
                ========================================
                """);
    }

    @Test
    void shouldMarkEventFailedWhenRetryBudgetIsExhausted() {

        UUID eventId = enqueueEvent();

        // Use a reduced retry budget of two attempts.
        // Zero retry delay keeps the test deterministic
        // without waiting for wall-clock backoff.
        int maxAttempts = 2;

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {

            var claim = workerRepository.claimNext(destination, LEASE, maxAttempts).orElseThrow();

            assertEquals(attempt, claim.attemptCount());

            assertTrue(workerRepository.markPublicationFailed(eventId, claim.lockToken(), "PERSISTENT_FAILURE", Duration.ZERO, maxAttempts));
        }

        var event = outboxRepository.findById(eventId).orElseThrow();

        assertEquals(OutboxStatus.FAILED, event.getStatus());

        assertEquals(maxAttempts, event.getAttemptCount());

        assertNull(event.getLockToken());

        assertNull(event.getLockedUntil());

        assertNotNull(event.getLastError());

        assertTrue(workerRepository.claimNext(destination, LEASE, maxAttempts).isEmpty());

        System.out.println("""
                
                ========================================
                    OUTBOX RETRY EXHAUSTED TEST
                ========================================
                Maximum attempts : 2
                Actual attempts  : 2
                Final status     : FAILED
                Event retained   : true
                Further claim    : false
                ========================================
                """);
    }

    @Test
    void shouldReclaimExpiredWorkerLease() {

        UUID eventId = enqueueEvent();

        var first = workerRepository.claimNext(destination, LEASE, MAX_ATTEMPTS).orElseThrow();

        // Move the test lease into the past instead of
        // sleeping for ninety seconds.
        //
        // Preserve the domain timestamp invariants:
        // locked_until must remain greater than updated_at.
        jdbcTemplate.update("""
                UPDATE outbox_events
                SET locked_until = GREATEST(
                        updated_at + INTERVAL '1 microsecond',
                        CURRENT_TIMESTAMP
                            - INTERVAL '1 millisecond'
                    )
                WHERE id = ?
                """, eventId);

        // Advance database wall-clock time just enough for
        // the explicitly shortened lease to become eligible.
        var second = workerRepository.claimNext(destination, LEASE, MAX_ATTEMPTS).orElseThrow();

        assertEquals(first.eventId(), second.eventId());

        assertNotEquals(first.lockToken(), second.lockToken());

        assertEquals(2, second.attemptCount());

        // The old worker cannot complete the new claim.
        assertFalse(workerRepository.markPublished(eventId, first.lockToken()));

        assertTrue(workerRepository.markPublished(eventId, second.lockToken()));

        System.out.println("""
                
                ========================================
                    OUTBOX LEASE RECOVERY TEST
                ========================================
                First worker       : CLAIMED
                First lease        : EXPIRED
                Second worker      : RECLAIMED
                New lock token     : true
                Stale worker update: REJECTED
                Final status       : PUBLISHED
                ========================================
                """);
    }

    @Test
    void shouldNotClaimEventsFromAnotherDestination() {

        String otherDestination = destination + ".other";

        var envelope = EventEnvelope.create("OtherEvent", UUID.randomUUID().toString(), Map.of("value", "other"), Instant.now());

        transactionTemplate.executeWithoutResult(status -> outboxService.enqueue("Test", otherDestination, envelope));

        try {

            assertTrue(workerRepository.claimNext(destination, LEASE, MAX_ATTEMPTS).isEmpty());

            assertEquals(OutboxStatus.PENDING, outboxRepository.findById(envelope.eventId()).orElseThrow().getStatus());

        } finally {

            jdbcTemplate.update("DELETE FROM outbox_events WHERE id = ?", envelope.eventId());
        }
    }
}
