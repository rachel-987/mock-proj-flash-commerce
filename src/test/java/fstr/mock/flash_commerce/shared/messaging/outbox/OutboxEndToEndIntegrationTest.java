package fstr.mock.flash_commerce.shared.messaging.outbox;

import fstr.mock.flash_commerce.shared.messaging.application.event.EventEnvelope;
import fstr.mock.flash_commerce.shared.messaging.infrastructure.kafka.KafkaRawEventPublisher;
import fstr.mock.flash_commerce.shared.messaging.outbox.domain.model.OutboxClaim;
import fstr.mock.flash_commerce.shared.messaging.outbox.domain.model.OutboxEvent;
import fstr.mock.flash_commerce.shared.messaging.outbox.domain.model.OutboxStatus;
import fstr.mock.flash_commerce.shared.messaging.outbox.application.port.out.OutboxRepository;
import fstr.mock.flash_commerce.shared.messaging.outbox.application.port.out.OutboxWorkerRepository;
import fstr.mock.flash_commerce.shared.messaging.outbox.application.service.OutboxPublisherService;
import fstr.mock.flash_commerce.shared.messaging.outbox.application.service.OutboxService;
import fstr.mock.flash_commerce.shared.messaging.application.port.out.RawEventPublisher;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import org.springframework.jdbc.core.JdbcTemplate;

import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.KafkaTestUtils;

import org.springframework.test.annotation.DirtiesContext;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * End-to-end reliability tests for the transactional outbox.
 * <p>
 * Real infrastructure:
 * - PostgreSQL
 * - Spring-managed database transactions
 * - Outbox persistence and worker claiming
 * - Embedded Kafka broker
 * - Kafka producer and consumer
 * <p>
 * Failure injection is limited to selected boundaries.
 * All other operations use real implementations.
 * <p>
 * These tests verify at-least-once publication behavior
 * rather than claiming exactly-once delivery.
 */
@SpringBootTest(properties = {"app.messaging.kafka.enabled=false", "app.messaging.kafka.lab.enabled=false", "app.messaging.outbox.enabled=false", "app.scheduling.enabled=false", "app.cache.product.invalidation.enabled=false", "spring.kafka.listener.auto-startup=false", "spring.jpa.show-sql=false", "logging.level.org.hibernate.SQL=OFF"})
@EmbeddedKafka(partitions = 1)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class OutboxEndToEndIntegrationTest {

    private static final Duration LEASE = Duration.ofSeconds(90);

    private static final Duration ACK_TIMEOUT = Duration.ofSeconds(40);

    private static final int MAX_ATTEMPTS = 5;

    // =====================================================
    // REAL DATABASE COMPONENTS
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

    @Autowired
    private JsonMapper jsonMapper;

    // =====================================================
    // KAFKA COMPONENTS
    // =====================================================

    @Autowired
    private EmbeddedKafkaBroker embeddedKafka;

    private DefaultKafkaProducerFactory<String, String> producerFactory;

    private KafkaConsumer<String, String> consumer;

    private RawEventPublisher realPublisher;

    private OutboxPublisherService publisherService;

    private TransactionTemplate transactionTemplate;

    /**
     * Every test receives its own Kafka topic and
     * database destination.
     * <p>
     * Existing payment outbox records are never claimed.
     */
    private String destination;

    private TopicPartition partition;

    // =====================================================
    // TEST LIFECYCLE
    // =====================================================

    @BeforeEach
    void setUp() {

        transactionTemplate = new TransactionTemplate(transactionManager);

        destination = "flashcommerce.test.outbox.e2e." + UUID.randomUUID();

        embeddedKafka.addTopics(destination);

        partition = new TopicPartition(destination, 0);

        configureProducer();

        configureConsumer();

        publisherService = createPublisherService(workerRepository, realPublisher);
    }

    /**
     * Create a real Kafka producer connected exclusively
     * to the embedded test broker.
     * <p>
     * The production Kafka feature flag remains disabled
     * to prevent accidental publication of existing data.
     */
    private void configureProducer() {

        Map<String, Object> producerProperties = KafkaTestUtils.producerProps(embeddedKafka);

        producerProperties.put("key.serializer", StringSerializer.class);

        producerProperties.put("value.serializer", StringSerializer.class);

        producerProperties.put("acks", "all");

        producerProperties.put("enable.idempotence", true);

        producerProperties.put("max.in.flight.requests.per.connection", 5);

        producerProperties.put("delivery.timeout.ms", 30000);

        producerProperties.put("request.timeout.ms", 10000);

        producerProperties.put("max.block.ms", 10000);

        producerFactory = new DefaultKafkaProducerFactory<>(producerProperties);

        KafkaTemplate<String, String> kafkaTemplate = new KafkaTemplate<>(producerFactory);

        // Use the actual production adapter rather than
        // mocking successful Kafka acknowledgments.
        realPublisher = new KafkaRawEventPublisher(kafkaTemplate);
    }

    private void configureConsumer() {

        Map<String, Object> consumerProperties = KafkaTestUtils.consumerProps(embeddedKafka, "outbox-e2e-" + UUID.randomUUID(), false);

        consumerProperties.put("key.deserializer", StringDeserializer.class);

        consumerProperties.put("value.deserializer", StringDeserializer.class);

        consumerProperties.put("auto.offset.reset", "earliest");

        consumer = new KafkaConsumer<>(consumerProperties);

        // Assign a known partition directly.
        // Consumer-group rebalancing is not the focus
        // of these producer-side reliability tests.
        consumer.assign(List.of(partition));

        consumer.seekToBeginning(List.of(partition));
    }

    @AfterEach
    void tearDown() {

        try {

            if (consumer != null) {

                consumer.close(Duration.ofSeconds(5));
            }

        } finally {

            try {

                if (producerFactory != null) {

                    producerFactory.destroy();
                }

            } finally {

                // Delete only records belonging to this test.
                // Never truncate the shared outbox table.
                if (destination != null) {

                    jdbcTemplate.update("""
                            DELETE FROM outbox_events
                            WHERE destination = ?
                            """, destination);
                }
            }
        }
    }

    // =====================================================
    // FIXTURE HELPERS
    // =====================================================

    private OutboxPublisherService createPublisherService(OutboxWorkerRepository repository, RawEventPublisher publisher) {

        return new OutboxPublisherService(repository, publisher, destination, LEASE, ACK_TIMEOUT, MAX_ATTEMPTS);
    }

    /**
     * Persist an event through the real OutboxService.
     * <p>
     * Enqueue requires an existing business transaction.
     * No Kafka operation occurs during event creation.
     */
    private OutboxEvent enqueueEvent() {

        UUID orderId = UUID.randomUUID();

        var envelope = EventEnvelope.create("PaymentSucceeded", orderId.toString(), Map.of("paymentId", UUID.randomUUID().toString(),

                "orderId", orderId.toString(),

                "amount", 12000000,

                "currency", "VND",

                "gatewayTransactionId", "GW-" + UUID.randomUUID()), Instant.now());

        transactionTemplate.executeWithoutResult(status -> outboxService.enqueue("Payment", destination, envelope));

        return loadEvent(envelope.eventId());
    }

    private OutboxEvent loadEvent(UUID eventId) {

        return outboxRepository.findById(eventId).orElseThrow();
    }

    /**
     * Poll until the expected number of records arrives
     * or the bounded timeout expires.
     * <p>
     * Avoid relying on arbitrary Thread.sleep() delays
     * for Kafka message delivery.
     */
    private List<ConsumerRecord<String, String>> readRecords(int expectedCount) {

        List<ConsumerRecord<String, String>> records = new ArrayList<>();

        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();

        while (records.size() < expectedCount && System.nanoTime() < deadline) {

            var batch = consumer.poll(Duration.ofMillis(500));

            batch.forEach(records::add);
        }

        assertEquals(expectedCount, records.size(), "Unexpected number of Kafka records");

        return records;
    }

    /**
     * The topic is new and has one partition.
     * Its end offset therefore represents the number
     * of records appended during this test.
     */
    private long kafkaRecordCount() {

        return consumer.endOffsets(List.of(partition), Duration.ofSeconds(10)).get(partition);
    }

    /**
     * Advance the retry schedule without waiting for
     * real exponential backoff.
     * <p>
     * Preserve the domain timestamp invariants.
     */
    private void makeRetryImmediatelyAvailable(UUID eventId) {

        int updated = jdbcTemplate.update("""
                UPDATE outbox_events
                SET next_attempt_at = GREATEST(
                        created_at,
                        CURRENT_TIMESTAMP
                    ),
                    version = version + 1
                WHERE id = ?
                  AND destination = ?
                  AND status = 'PENDING'
                """, eventId, destination);

        assertEquals(1, updated);
    }

    /**
     * Simulate a worker disappearing after Kafka ACK.
     * <p>
     * Move the lease into the past instead of waiting
     * ninety seconds during an automated test.
     * <p>
     * This is a test-only operation. Production code
     * must never rewrite event creation timestamps.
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
                  AND destination = ?
                  AND status = 'PROCESSING'
                """, eventId, destination);

        assertEquals(1, updated);
    }

    /**
     * Validate that publication does not alter the
     * original serialized event snapshot.
     */
    private void assertKafkaRecord(OutboxEvent event, ConsumerRecord<String, String> record) {

        assertEquals(destination, record.topic());

        assertEquals(event.getMessageKey(), record.key());

        // Compare the complete JSON string, not only
        // selected fields or equivalent JSON objects.
        assertEquals(event.getPayload(), record.value());

        var json = jsonMapper.readTree(record.value());

        assertEquals(event.getId().toString(), json.path("eventId").asText());
    }

    private void assertPublished(UUID eventId, int expectedAttempts) {

        var event = loadEvent(eventId);

        assertAll(() -> assertEquals(OutboxStatus.PUBLISHED, event.getStatus()), () -> assertEquals(expectedAttempts, event.getAttemptCount()), () -> assertNotNull(event.getPublishedAt()), () -> assertNull(event.getLockToken()), () -> assertNull(event.getLockedUntil()), () -> assertNull(event.getLastError()));
    }

    // =====================================================
    // TC01 - REAL END-TO-END KAFKA PUBLICATION
    // =====================================================

    @Test
    void shouldPublishStoredOutboxEventToKafka() {

        OutboxEvent original = enqueueEvent();

        assertEquals(OutboxStatus.PENDING, original.getStatus());

        assertEquals(0L, kafkaRecordCount());

        AtomicInteger networkCalls = new AtomicInteger();

        /**
         * Decorate the actual publisher to inspect
         * the transaction boundary at send time.
         */
        RawEventPublisher verifiedPublisher = (topic, key, payload) -> {

            // The database claim transaction must
            // already be committed before network I/O.
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive(), "Kafka send must run outside DB transaction");

            // Independently verify the claim is
            // already visible in persisted state.
            var claimed = loadEvent(original.getId());

            assertEquals(OutboxStatus.PROCESSING, claimed.getStatus());

            assertNotNull(claimed.getLockToken());

            networkCalls.incrementAndGet();

            return realPublisher.publish(topic, key, payload);
        };

        var verifiedService = createPublisherService(workerRepository, verifiedPublisher);

        // The actual Kafka producer sends the event,
        // receives acknowledgment and completes TX4.
        assertTrue(verifiedService.publishNext());

        var record = readRecords(1).getFirst();

        assertKafkaRecord(original, record);

        assertPublished(original.getId(), 1);

        assertEquals(Long.valueOf(2L), loadEvent(original.getId()).getVersion());

        // Published events must never be selected again
        // during ordinary polling.
        assertFalse(verifiedService.publishNext());

        assertEquals(1, networkCalls.get());

        assertEquals(1L, kafkaRecordCount());

        System.out.printf("""
                
                ========================================
                    OUTBOX END-TO-END PUBLICATION
                ========================================
                Event ID             : %s
                Kafka topic          : %s
                Kafka partition      : %d
                Kafka offset         : %d
                Exact JSON payload   : true
                Message key matched  : true
                Active DB TX on send : false
                Kafka records        : %d
                Publication attempts : 1
                Final outbox status  : PUBLISHED
                Republish attempted  : false
                ========================================
                %n""", original.getId(), record.topic(), record.partition(), record.offset(), kafkaRecordCount());
    }

    // =====================================================
    // TC02 - PUBLICATION FAILURE AND RETRY
    // =====================================================

    @Test
    void shouldRecoverFromPublicationFailure() {

        OutboxEvent original = enqueueEvent();

        AtomicInteger publicationCalls = new AtomicInteger();

        /**
         * Fail the first publication before contacting Kafka.
         *
         * Subsequent calls use the real Kafka adapter.
         * This isolates application-level retry behavior
         * without requiring a broker restart.
         */
        RawEventPublisher failOncePublisher = (topic, key, payload) -> {

            int attempt = publicationCalls.incrementAndGet();

            if (attempt == 1) {

                return CompletableFuture.failedFuture(new IllegalStateException("Simulated temporary broker failure"));
            }

            return realPublisher.publish(topic, key, payload);
        };

        var retryingService = createPublisherService(workerRepository, failOncePublisher);

        // First publication attempt fails.
        assertTrue(retryingService.publishNext());

        var failedAttempt = loadEvent(original.getId());

        // The event must remain recoverable.
        assertEquals(OutboxStatus.PENDING, failedAttempt.getStatus());

        assertEquals(1, failedAttempt.getAttemptCount());

        assertNotNull(failedAttempt.getLastError());

        assertNull(failedAttempt.getPublishedAt());

        assertNull(failedAttempt.getLockToken());

        assertEquals(failedAttempt.getUpdatedAt().plusSeconds(1), failedAttempt.getNextAttemptAt());

        assertEquals(0L, kafkaRecordCount());

        // Make the scheduled retry eligible immediately.
        makeRetryImmediatelyAvailable(original.getId());

        // Second attempt uses the actual Kafka producer.
        assertTrue(retryingService.publishNext());

        var record = readRecords(1).getFirst();

        assertKafkaRecord(original, record);

        assertPublished(original.getId(), 2);

        assertEquals(2, publicationCalls.get());

        assertEquals(1L, kafkaRecordCount());

        assertFalse(retryingService.publishNext());

        System.out.printf("""
                
                ========================================
                    OUTBOX END-TO-END RETRY RECOVERY
                ========================================
                First publication    : FAILED (INJECTED)
                Status after failure : PENDING
                Retry delay          : 1 second
                Second publication   : SUCCESS
                Publication attempts : %d
                Kafka records        : %d
                Original payload     : PRESERVED
                Final status         : PUBLISHED
                Event lost           : false
                ========================================
                %n""", publicationCalls.get(), kafkaRecordCount());
    }

    // =====================================================
    // TC03 - ACK SUCCESS, DATABASE UPDATE FAILURE
    // =====================================================

    /**
     * Reproduce the unavoidable failure window between
     * Kafka acknowledgment and database state completion.
     * <p>
     * First publication:
     * Claim event.
     * Publish to Kafka successfully.
     * Fail before markPublished completes.
     * <p>
     * Recovery:
     * Expire the original worker lease.
     * Reclaim the same event.
     * Publish the same payload again.
     * Successfully mark the event as PUBLISHED.
     * <p>
     * Expected:
     * Two Kafka records.
     * One stable business event identity.
     * <p>
     * This is why producer idempotence alone cannot
     * replace consumer-side durable deduplication.
     */
    @Test
    void shouldRepublishAfterKafkaAckAndDatabaseFailure() {

        OutboxEvent original = enqueueEvent();

        AtomicInteger completionAttempts = new AtomicInteger();

        /**
         * Delegate every repository operation to the
         * real Spring-managed repository proxy.
         *
         * Override only the first markPublished call.
         * The real claim and completion transactions
         * retain their production transaction boundaries.
         */
        OutboxWorkerRepository failingRepository = mock(OutboxWorkerRepository.class, withSettings().defaultAnswer(org.mockito.AdditionalAnswers.delegatesTo(workerRepository)));

        doAnswer(invocation -> {

            UUID eventId = invocation.getArgument(0);

            UUID lockToken = invocation.getArgument(1);

            int attempt = completionAttempts.incrementAndGet();

            if (attempt == 1) {

                // Kafka has already acknowledged the send.
                //
                // Simulate a failure at the database
                // completion boundary before PUBLISHED
                // can be persisted.
                throw new IllegalStateException("Injected DB failure after Kafka ACK");
            }

            return workerRepository.markPublished(eventId, lockToken);

        }).when(failingRepository).markPublished(any(UUID.class), any(UUID.class));

        var failingService = createPublisherService(failingRepository, realPublisher);

        // -------------------------------------------------
        // PHASE 1: KAFKA ACK + DATABASE FAILURE
        // -------------------------------------------------

        var exception = assertThrows(IllegalStateException.class, failingService::publishNext);

        assertEquals("Injected DB failure after Kafka ACK", exception.getMessage());

        // Read the real Kafka record to demonstrate that
        // the broker accepted the event before the failure.
        var firstRecord = readRecords(1).getFirst();

        assertKafkaRecord(original, firstRecord);

        var processingEvent = loadEvent(original.getId());

        assertEquals(OutboxStatus.PROCESSING, processingEvent.getStatus());

        assertEquals(1, processingEvent.getAttemptCount());

        assertNotNull(processingEvent.getLockToken());

        assertNull(processingEvent.getPublishedAt());

        UUID oldToken = processingEvent.getLockToken();

        assertEquals(1L, kafkaRecordCount());

        // An active worker lease must prevent immediate
        // duplicate publication by another worker.
        assertFalse(publisherService.publishNext());

        assertEquals(1L, kafkaRecordCount());

        System.out.printf("""
                
                ========================================
                    OUTBOX ACK / DB FAILURE
                ========================================
                Kafka acknowledgment : SUCCESS
                Kafka offset         : %d
                Database completion  : FAILED (INJECTED)
                Kafka records        : 1
                Outbox status        : PROCESSING
                Active lease reclaim : REJECTED
                ========================================
                %n""", firstRecord.offset());

        // -------------------------------------------------
        // PHASE 2: LEASE EXPIRATION AND RECOVERY
        // -------------------------------------------------

        expireLease(original.getId());

        // Use a fresh service with the real repository.
        // This represents a different publishing worker.
        var recoveredService = createPublisherService(workerRepository, realPublisher);

        assertTrue(recoveredService.publishNext());

        var secondRecord = readRecords(1).getFirst();

        assertKafkaRecord(original, secondRecord);

        assertPublished(original.getId(), 2);

        // Two separate application-level publication calls
        // produce two broker records despite producer
        // idempotence being enabled.
        assertEquals(2L, kafkaRecordCount());

        assertEquals(firstRecord.partition(), secondRecord.partition());

        assertEquals(firstRecord.offset() + 1, secondRecord.offset());

        assertEquals(firstRecord.key(), secondRecord.key());

        assertEquals(firstRecord.value(), secondRecord.value());

        // The previous worker cannot modify the completed
        // event using its obsolete ownership token.
        assertFalse(workerRepository.markPublished(original.getId(), oldToken));

        assertFalse(recoveredService.publishNext());

        assertEquals(2L, kafkaRecordCount());

        System.out.printf("""
                
                ========================================
                    OUTBOX DUPLICATE DELIVERY RECOVERY
                ========================================
                Event ID             : %s
                First Kafka offset   : %d
                Second Kafka offset  : %d
                Kafka records        : %d
                Unique event IDs     : 1
                Duplicate records    : 1
                Same message key     : true
                Same JSON payload    : true
                Producer idempotence : ENABLED
                Publication attempts : 2
                Stale worker update  : REJECTED
                Final outbox status  : PUBLISHED
                Event lost           : false
                Inbox required       : true
                ========================================
                %n""", original.getId(), firstRecord.offset(), secondRecord.offset(), kafkaRecordCount());
    }
}
