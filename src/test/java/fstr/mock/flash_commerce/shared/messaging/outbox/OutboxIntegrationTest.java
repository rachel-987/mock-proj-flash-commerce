package fstr.mock.flash_commerce.shared.messaging.outbox;

import fstr.mock.flash_commerce.shared.messaging.application.event.EventEnvelope;
import fstr.mock.flash_commerce.shared.messaging.outbox.domain.model.OutboxStatus;
import fstr.mock.flash_commerce.shared.messaging.outbox.application.port.out.OutboxRepository;
import fstr.mock.flash_commerce.shared.messaging.outbox.application.service.OutboxService;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import org.springframework.jdbc.core.JdbcTemplate;

import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {"app.messaging.kafka.enabled=false", "app.messaging.kafka.lab.enabled=false", "app.scheduling.enabled=false", "app.cache.product.invalidation.enabled=false", "spring.jpa.show-sql=false", "logging.level.org.hibernate.SQL=OFF"})
class OutboxIntegrationTest {

    private static final String TOPIC = "flashcommerce.payment.events.v1";

    @Autowired
    private OutboxService outboxService;

    @Autowired
    private OutboxRepository outboxRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private JsonMapper jsonMapper;

    private TransactionTemplate transactionTemplate;

    private final List<UUID> eventIds = new ArrayList<>();

    private final List<UUID> businessIds = new ArrayList<>();

    @BeforeEach
    void setUp() {

        transactionTemplate = new TransactionTemplate(transactionManager);

        // Test-only table that represents business state.
        //
        // We use a separate fixture instead of modifying
        // real orders or payments during this foundation test.
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS
                    outbox_test_business_records (
                        id UUID PRIMARY KEY,
                        status VARCHAR(20) NOT NULL
                    )
                """);
    }

    @AfterEach
    void tearDown() {

        // The current project uses a shared local database.
        // Delete only records created by this test.
        // Never truncate real business tables.
        for (UUID eventId : eventIds) {

            jdbcTemplate.update("DELETE FROM outbox_events WHERE id = ?", eventId);
        }

        for (UUID businessId : businessIds) {

            jdbcTemplate.update("""
                    DELETE FROM outbox_test_business_records
                    WHERE id = ?
                    """, businessId);
        }
    }

    private EventEnvelope<Map<String, String>> createEvent() {

        var event = EventEnvelope.create("PaymentSucceeded", UUID.randomUUID().toString(), Map.of("paymentId", UUID.randomUUID().toString(), "status", "SUCCEEDED", "currency", "VND"), Instant.now());

        eventIds.add(event.eventId());

        return event;
    }

    private UUID createBusinessId() {

        UUID id = UUID.randomUUID();

        businessIds.add(id);

        return id;
    }

    private void insertBusinessRecord(UUID businessId) {

        // JdbcTemplate uses the Spring-managed connection.
        // With a shared DataSource and the configured JPA
        // transaction manager, this participates in the
        // same local database transaction.
        jdbcTemplate.update("""
                INSERT INTO outbox_test_business_records (
                    id,
                    status
                )
                VALUES (?, ?)
                """, businessId, "SUCCEEDED");
    }

    private long businessRecordCount(UUID businessId) {

        Long count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM outbox_test_business_records
                WHERE id = ?
                """, Long.class, businessId);

        return count == null ? 0 : count;
    }

    @Test
    void shouldAppendEventSuccessfully() {

        var envelope = createEvent();

        var saved = transactionTemplate.execute(transactionStatus -> outboxService.enqueue("Payment", TOPIC, envelope));

        assertNotNull(saved);

        var persisted = outboxRepository.findById(envelope.eventId()).orElseThrow();

        assertAll(() -> assertEquals(envelope.eventId(), persisted.getId()), () -> assertEquals(OutboxStatus.PENDING, persisted.getStatus()), () -> assertEquals(0, persisted.getAttemptCount()), () -> assertEquals(TOPIC, persisted.getDestination()), () -> assertNotNull(persisted.getVersion()));

        System.out.println("""
                
                ========================================
                    OUTBOX PERSISTENCE TEST
                ========================================
                Event ID         : %s
                Status           : %s
                Attempt count    : %d
                Version          : %d
                Persisted        : true
                ========================================
                """.formatted(persisted.getId(), persisted.getStatus(), persisted.getAttemptCount(), persisted.getVersion()));
    }

    @Test
    void shouldStoreCompleteSerializedEnvelope() {

        var envelope = createEvent();

        transactionTemplate.executeWithoutResult(transactionStatus -> outboxService.enqueue("Payment", TOPIC, envelope));

        var persisted = outboxRepository.findById(envelope.eventId()).orElseThrow();

        // Verify the stored snapshot can be consumed
        // using the same event envelope contract.
        var json = jsonMapper.readTree(persisted.getPayload());

        assertAll(() -> assertEquals(envelope.eventId().toString(), json.path("eventId").asText()), () -> assertEquals(envelope.aggregateId(), json.path("aggregateId").asText()), () -> assertEquals(envelope.eventType(), json.path("eventType").asText()), () -> assertEquals(1, json.path("eventVersion").intValue()), () -> assertEquals(envelope.aggregateId(), persisted.getMessageKey()), () -> assertEquals("SUCCEEDED", json.path("payload").path("status").asText()));
    }

    @Test
    void shouldRejectEnqueueWithoutTransaction() {

        var envelope = createEvent();

        // MANDATORY propagation must reject callers
        // that do not have an active transaction.
        assertThrows(IllegalTransactionStateException.class, () -> outboxService.enqueue("Payment", TOPIC, envelope));

        assertTrue(outboxRepository.findById(envelope.eventId()).isEmpty());
    }

    @Test
    void shouldRollbackOutboxEventWithTransaction() {

        var envelope = createEvent();

        assertThrows(IllegalStateException.class, () -> transactionTemplate.executeWithoutResult(status -> {

            outboxService.enqueue("Payment", TOPIC, envelope);

            // Failure occurs after flush
            // but before transaction commit.
            throw new IllegalStateException("Simulated business failure");
        }));

        // Query outside the rolled-back transaction.
        assertTrue(outboxRepository.findById(envelope.eventId()).isEmpty());

        System.out.println("""
                
                ========================================
                    OUTBOX ROLLBACK TEST
                ========================================
                Outbox insert attempted : true
                Business transaction    : ROLLED BACK
                Persisted outbox event  : false
                ========================================
                """);
    }

    @Test
    void shouldCommitBusinessDataAndOutboxAtomically() {

        UUID businessId = createBusinessId();

        var envelope = createEvent();

        transactionTemplate.executeWithoutResult(transactionStatus -> {

            // First database write: business state.
            insertBusinessRecord(businessId);

            // Second database write: outgoing event.
            outboxService.enqueue("Payment", TOPIC, envelope);
        });

        assertEquals(1L, businessRecordCount(businessId));

        assertTrue(outboxRepository.findById(envelope.eventId()).isPresent());

        System.out.println("""
                
                ========================================
                    OUTBOX ATOMIC COMMIT TEST
                ========================================
                Business records : 1
                Outbox records   : 1
                Transaction      : COMMITTED
                Atomic result    : true
                ========================================
                """);
    }

    @Test
    void shouldRollbackBusinessDataAndOutboxAtomically() {

        UUID businessId = createBusinessId();

        var envelope = createEvent();

        assertThrows(IllegalStateException.class, () -> transactionTemplate.executeWithoutResult(status -> {

            insertBusinessRecord(businessId);

            outboxService.enqueue("Payment", TOPIC, envelope);

            // Simulate a failure after both
            // writes have been executed.
            throw new IllegalStateException("Simulated rollback");
        }));

        assertEquals(0L, businessRecordCount(businessId));

        assertTrue(outboxRepository.findById(envelope.eventId()).isEmpty());

        System.out.println("""
                
                ========================================
                    OUTBOX ATOMIC ROLLBACK TEST
                ========================================
                Business records : 0
                Outbox records   : 0
                Transaction      : ROLLED BACK
                Atomic result    : true
                ========================================
                """);
    }

    @Test
    void shouldRejectDuplicateEventIdWithoutOverwriting() {

        var envelope = createEvent();

        transactionTemplate.executeWithoutResult(status -> outboxService.enqueue("Payment", TOPIC, envelope));

        String originalPayload = outboxRepository.findById(envelope.eventId()).orElseThrow().getPayload();

        var duplicate = new EventEnvelope<>(envelope.eventId(), envelope.eventType(), envelope.eventVersion(), envelope.aggregateId(), envelope.occurredAt(), Map.of("status", "FAILED"));

        // A separate transaction attempts to insert a
        // duplicate identity with different content.
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () -> transactionTemplate.executeWithoutResult(status -> {

            outboxService.enqueue("Payment", TOPIC, duplicate);
        }));

        var persisted = outboxRepository.findById(envelope.eventId()).orElseThrow();

        // The original event must remain immutable.
        assertEquals(originalPayload, persisted.getPayload());

        System.out.println("""
                
                ========================================
                    OUTBOX DUPLICATE ID TEST
                ========================================
                Duplicate insertion : REJECTED
                Original payload    : PRESERVED
                Event overwritten   : false
                ========================================
                """);
    }

    @Test
    void shouldRecordOutboxWhenKafkaIsDisabled() {

        var envelope = createEvent();

        // Kafka infrastructure is disabled by the
        // SpringBootTest properties.
        transactionTemplate.executeWithoutResult(status -> outboxService.enqueue("Payment", TOPIC, envelope));

        var persisted = outboxRepository.findById(envelope.eventId()).orElseThrow();

        assertEquals(OutboxStatus.PENDING, persisted.getStatus());

        System.out.println("""
                
                ========================================
                    OUTBOX WITHOUT KAFKA TEST
                ========================================
                Kafka integration : DISABLED
                Outbox insertion  : SUCCESS
                Event status      : PENDING
                ========================================
                """);
    }
}