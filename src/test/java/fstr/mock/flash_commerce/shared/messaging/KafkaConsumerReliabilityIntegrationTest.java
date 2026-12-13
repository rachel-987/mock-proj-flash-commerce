package fstr.mock.flash_commerce.shared.messaging;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;

import org.apache.kafka.clients.producer.ProducerRecord;

import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;

import org.springframework.context.annotation.Configuration;

import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;

import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.KafkaTestUtils;

import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import java.time.Duration;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@SpringJUnitConfig(KafkaConsumerReliabilityIntegrationTest.TestConfig.class)
@EmbeddedKafka(partitions = 1)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class KafkaConsumerReliabilityIntegrationTest {

    private static final Duration POLL_TIMEOUT = Duration.ofMillis(500);

    private static final Duration TEST_TIMEOUT = Duration.ofSeconds(15);

    @Configuration(proxyBeanMethods = false)
    static class TestConfig {
    }

    @Autowired
    private EmbeddedKafkaBroker broker;

    private DefaultKafkaProducerFactory<String, String> producerFactory;

    private KafkaTemplate<String, String> kafkaTemplate;

    private String topic;

    private String groupId;

    private String eventId;

    private TopicPartition partition;

    @BeforeEach
    void setUp() throws Exception {

        // Isolate every test with a separate topic and group.
        topic = "reliability-" + UUID.randomUUID();

        groupId = "reliability-group-" + UUID.randomUUID();

        eventId = UUID.randomUUID().toString();

        partition = new TopicPartition(topic, 0);

        broker.addTopics(topic);

        Map<String, Object> properties = KafkaTestUtils.producerProps(broker);

        properties.put("acks", "all");

        producerFactory = new DefaultKafkaProducerFactory<>(properties, new StringSerializer(), new StringSerializer());

        kafkaTemplate = new KafkaTemplate<>(producerFactory);

        // Every test starts with exactly one event.
        var result = kafkaTemplate.send(new ProducerRecord<>(topic, 0, "ORD-001", eventId)).get(10, TimeUnit.SECONDS);

        assertEquals(0L, result.getRecordMetadata().offset());
    }

    @AfterEach
    void tearDown() {

        if (producerFactory != null) {
            producerFactory.destroy();
        }
    }

    /**
     * Create a consumer with explicit partition assignment.
     * <p>
     * This isolates offset recovery from group rebalancing.
     */
    private Consumer<String, String> createConsumer() {

        Map<String, Object> properties = KafkaTestUtils.consumerProps(broker, groupId, false);

        properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");

        properties.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, 1);

        Consumer<String, String> consumer = new DefaultKafkaConsumerFactory<>(properties, new StringDeserializer(), new StringDeserializer()).createConsumer();

        // Do not seek manually after assignment.
        // Kafka must restore the committed offset.
        consumer.assign(List.of(partition));

        return consumer;
    }

    private ConsumerRecord<String, String> pollOne(Consumer<String, String> consumer) {

        long deadline = System.nanoTime() + TEST_TIMEOUT.toNanos();

        while (System.nanoTime() < deadline) {

            var records = consumer.poll(POLL_TIMEOUT);

            if (!records.isEmpty()) {
                return records.iterator().next();
            }
        }

        throw new AssertionError("Expected Kafka record was not received");
    }

    private void commit(Consumer<String, String> consumer, ConsumerRecord<String, String> record) {

        // Kafka stores the next offset to consume.
        consumer.commitSync(Map.of(partition, new OffsetAndMetadata(record.offset() + 1)));
    }

    private Long committedOffset(Consumer<String, String> consumer) {

        OffsetAndMetadata metadata = consumer.committed(Set.of(partition)).get(partition);

        return metadata == null ? null : metadata.offset();
    }

    /**
     * Verify that the consumer reaches the log end
     * without receiving the previously committed record.
     */
    private void assertNoMoreRecords(Consumer<String, String> consumer) {

        assertEquals(1L, consumer.position(partition));

        long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();

        while (System.nanoTime() < deadline) {

            assertTrue(consumer.poll(POLL_TIMEOUT).isEmpty(), "Committed event must not be delivered again");
        }
    }

    @Test
    void shouldDistinguishPositionFromCommittedOffset() {

        try (var consumer = createConsumer()) {

            assertNull(committedOffset(consumer));

            var record = pollOne(consumer);

            assertEquals(0L, record.offset());

            // Poll advances position but does not commit.
            assertEquals(1L, consumer.position(partition));

            assertNull(committedOffset(consumer));

            commit(consumer, record);

            assertEquals(Long.valueOf(1L), committedOffset(consumer));

            System.out.println("""
                    
                    ========================================
                        POSITION VS COMMITTED OFFSET
                    ========================================
                    Record offset       : 0
                    Consumer position   : 1
                    Commit before       : null
                    Commit after        : 1
                    ========================================
                    """);
        }
    }

    @Test
    void shouldRedeliverEventWhenOffsetWasNotCommitted() {

        // First consumer receives the event but
        // disappears without committing its offset.
        try (var firstConsumer = createConsumer()) {

            var firstRecord = pollOne(firstConsumer);

            assertEquals(eventId, firstRecord.value());

            assertNull(committedOffset(firstConsumer));
        }

        // New consumer restores group progress.
        try (var secondConsumer = createConsumer()) {

            var redelivered = pollOne(secondConsumer);

            assertEquals(eventId, redelivered.value());

            assertEquals(0L, redelivered.offset());

            commit(secondConsumer, redelivered);

            System.out.println("""
                    
                    ========================================
                        UNCOMMITTED OFFSET REDELIVERY
                    ========================================
                    First delivery offset : 0
                    Next delivery offset  : 0
                    Redelivered           : true
                    Same event ID         : true
                    ========================================
                    """);
        }
    }

    @Test
    void shouldNotRedeliverCommittedEvent() {

        try (var firstConsumer = createConsumer()) {

            var record = pollOne(firstConsumer);

            commit(firstConsumer, record);

            assertEquals(Long.valueOf(1L), committedOffset(firstConsumer));
        }

        try (var secondConsumer = createConsumer()) {

            assertNoMoreRecords(secondConsumer);

            System.out.println("""
                    
                    ========================================
                        COMMITTED OFFSET RECOVERY
                    ========================================
                    Last processed offset : 0
                    Committed offset      : 1
                    Resume position       : 1
                    Redelivered           : false
                    ========================================
                    """);
        }
    }

    @Test
    void shouldDemonstrateLostProcessingWhenCommitOccursFirst() {

        AtomicInteger businessEffects = new AtomicInteger();

        try (var firstConsumer = createConsumer()) {

            var record = pollOne(firstConsumer);

            // Incorrect design: commit the offset first.
            commit(firstConsumer, record);

            // Simulate failure before business processing.
            // No business effect is applied.
        }

        try (var secondConsumer = createConsumer()) {

            assertNoMoreRecords(secondConsumer);

            assertEquals(0, businessEffects.get());

            System.out.println("""
                    
                    ========================================
                        COMMIT FIRST - LOST PROCESSING
                    ========================================
                    Events published      : 1
                    Offset committed      : true
                    Business effects      : 0
                    Redelivered           : false
                    Business processing   : LOST
                    ========================================
                    """);
        }
    }

    @Test
    void shouldDemonstrateDuplicateBusinessProcessing() {

        AtomicInteger businessEffects = new AtomicInteger();

        try (var firstConsumer = createConsumer()) {

            var record = pollOne(firstConsumer);

            assertEquals(eventId, record.value());

            // Simulate a committed business transaction.
            businessEffects.incrementAndGet();

            // Simulate failure before Kafka offset commit.
            assertNull(committedOffset(firstConsumer));
        }

        try (var secondConsumer = createConsumer()) {

            var redelivered = pollOne(secondConsumer);

            assertEquals(eventId, redelivered.value());

            // Non-idempotent handler applies the effect again.
            businessEffects.incrementAndGet();

            commit(secondConsumer, redelivered);
        }

        assertEquals(2, businessEffects.get());

        System.out.println("""
                
                ========================================
                    DUPLICATE BUSINESS PROCESSING
                ========================================
                Unique business events : 1
                Kafka deliveries       : 2
                Business effects       : 2
                Idempotency required   : true
                ========================================
                """);
    }

    @Test
    void shouldPreventDuplicateBusinessEffectsWithIdempotency() {

        Set<String> processedEvents = new HashSet<>();

        AtomicInteger deliveries = new AtomicInteger();

        AtomicInteger businessEffects = new AtomicInteger();

        try (var firstConsumer = createConsumer()) {

            var record = pollOne(firstConsumer);

            deliveries.incrementAndGet();

            processIdempotently(record.value(), processedEvents, businessEffects);

            // Simulate failure before offset commit.
            assertNull(committedOffset(firstConsumer));
        }

        try (var secondConsumer = createConsumer()) {

            var redelivered = pollOne(secondConsumer);

            deliveries.incrementAndGet();

            processIdempotently(redelivered.value(), processedEvents, businessEffects);

            commit(secondConsumer, redelivered);
        }

        assertAll(() -> assertEquals(2, deliveries.get()), () -> assertEquals(1, processedEvents.size()), () -> assertEquals(1, businessEffects.get()));

        System.out.println("""
                
                ========================================
                    IDEMPOTENT BUSINESS PROCESSING
                ========================================
                Unique business events : 1
                Kafka deliveries       : 2
                Processed event IDs    : 1
                Business effects       : 1
                Duplicate skipped      : true
                ========================================
                """);
    }

    /**
     * Educational simulation only.
     * <p>
     * The set is not durable or transactional.
     * A real implementation must persist event identity
     * and business changes in the same DB transaction.
     */
    private void processIdempotently(String receivedEventId, Set<String> processedEvents, AtomicInteger businessEffects) {

        if (!processedEvents.add(receivedEventId)) {
            return;
        }

        businessEffects.incrementAndGet();
    }
}
