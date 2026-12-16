package fstr.mock.flash_commerce.shared.messaging;

import fstr.mock.flash_commerce.shared.messaging.infrastructure.config.KafkaErrorHandlingConfiguration;
import fstr.mock.flash_commerce.shared.messaging.exception.InvalidEventException;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;

import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;

import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;

import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.KafkaMessageListenerContainer;
import org.springframework.kafka.listener.AcknowledgingMessageListener;

import org.springframework.kafka.support.KafkaHeaders;

import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.ContainerTestUtils;
import org.springframework.kafka.test.utils.KafkaTestUtils;

import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import org.springframework.context.annotation.Configuration;

import java.nio.charset.StandardCharsets;

import java.time.Duration;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;

import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringJUnitConfig(KafkaErrorHandlingIntegrationTest.TestConfig.class)
@EmbeddedKafka(partitions = 1)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class KafkaErrorHandlingIntegrationTest {

    @Configuration(proxyBeanMethods = false)
    static class TestConfig {
    }

    @Autowired
    private EmbeddedKafkaBroker broker;

    private DefaultKafkaProducerFactory<String, String> producerFactory;

    private KafkaTemplate<String, String> kafkaTemplate;

    private KafkaMessageListenerContainer<String, String> container;

    private Admin admin;

    private String topic;

    private String dltTopic;

    private String groupId;

    private TopicPartition sourcePartition;

    @BeforeEach
    void setUp() throws Exception {

        // Use isolated topics and groups to avoid test-order
        // dependencies and previously committed offsets.
        topic = "error-handling-" + UUID.randomUUID();

        dltTopic = topic + ".DLT";

        groupId = "error-group-" + UUID.randomUUID();

        sourcePartition = new TopicPartition(topic, 0);

        broker.addTopics(topic, dltTopic);

        Map<String, Object> producerProperties = KafkaTestUtils.producerProps(broker);

        producerProperties.put("acks", "all");

        producerFactory = new DefaultKafkaProducerFactory<>(producerProperties, new StringSerializer(), new StringSerializer());

        kafkaTemplate = new KafkaTemplate<>(producerFactory);

        admin = Admin.create(Map.of("bootstrap.servers", broker.getBrokersAsString()));
    }

    @AfterEach
    void tearDown() {

        // Stop the listener before destroying its producer
        // and administration resources.
        if (container != null) {
            container.stop();
        }

        if (producerFactory != null) {
            producerFactory.destroy();
        }

        if (admin != null) {
            admin.close(Duration.ofSeconds(5));
        }
    }

    /**
     * Reuse the real error-handling configuration.
     * <p>
     * Only the listener's business behavior is replaced
     * with controlled failure scenarios.
     */
    private DefaultErrorHandler createErrorHandler() {

        var configuration = new KafkaErrorHandlingConfiguration();

        var recoverer = configuration.deadLetterPublishingRecoverer(kafkaTemplate);

        return configuration.kafkaErrorHandler(recoverer);
    }

    private void startListener(AcknowledgingMessageListener<String, String> listener, DefaultErrorHandler errorHandler) {

        Map<String, Object> consumerProperties = KafkaTestUtils.consumerProps(broker, groupId, false);

        consumerProperties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");

        var consumerFactory = new DefaultKafkaConsumerFactory<>(consumerProperties, new StringDeserializer(), new StringDeserializer());

        ContainerProperties properties = new ContainerProperties(topic);

        properties.setGroupId(groupId);

        // Match the application's acknowledgment policy.
        properties.setAckMode(ContainerProperties.AckMode.MANUAL_IMMEDIATE);

        properties.setSyncCommits(true);

        properties.setPollTimeout(500L);

        properties.setMessageListener(listener);

        container = new KafkaMessageListenerContainer<>(consumerFactory, properties);

        container.setCommonErrorHandler(errorHandler);

        container.start();

        // Do not publish until the listener owns its partition.
        // This avoids races during consumer startup.
        ContainerTestUtils.waitForAssignment(container, 1);
    }

    private void publish(String value) throws Exception {

        kafkaTemplate.send(topic, "ORD-001", value).get(10, TimeUnit.SECONDS);
    }

    private Consumer<String, String> createDltConsumer() {

        Map<String, Object> properties = KafkaTestUtils.consumerProps(broker, "dlt-reader-" + UUID.randomUUID(), false);

        properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");

        var consumer = new DefaultKafkaConsumerFactory<>(properties, new StringDeserializer(), new StringDeserializer()).createConsumer();

        // Explicit assignment is sufficient because the DLT
        // has only one partition in this focused test.
        consumer.assign(List.of(new TopicPartition(dltTopic, 0)));

        return consumer;
    }

    private ConsumerRecord<String, String> readDeadLetter() {

        try (var consumer = createDltConsumer()) {

            long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();

            while (System.nanoTime() < deadline) {

                var records = consumer.poll(Duration.ofMillis(500));

                if (!records.isEmpty()) {
                    return records.iterator().next();
                }
            }
        }

        throw new AssertionError("Expected dead-letter record was not received");
    }

    private long committedOffset() {

        try {

            OffsetAndMetadata metadata = admin.listConsumerGroupOffsets(groupId).partitionsToOffsetAndMetadata().get(5, TimeUnit.SECONDS).get(sourcePartition);

            // -1 represents an offset that has never been committed.
            return metadata == null ? -1L : metadata.offset();

        } catch (Exception ex) {

            throw new IllegalStateException("Unable to inspect committed offset", ex);
        }
    }

    private long dltRecordCount() {

        try (var consumer = createDltConsumer()) {

            TopicPartition partition = new TopicPartition(dltTopic, 0);

            // Topics are fresh and use continuous offsets.
            return consumer.endOffsets(List.of(partition)).get(partition);
        }
    }

    /**
     * Wait for an asynchronous Kafka condition.
     * <p>
     * Use a bounded wait instead of assuming that a fixed
     * Thread.sleep duration is sufficient for every machine.
     */
    private void awaitCondition(BooleanSupplier condition) throws InterruptedException {

        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();

        while (System.nanoTime() < deadline) {

            if (condition.getAsBoolean()) {
                return;
            }

            Thread.sleep(100L);
        }

        assertTrue(condition.getAsBoolean(), "Kafka condition was not satisfied before timeout");
    }

    private String readStringHeader(ConsumerRecord<String, String> record, String name) {

        var header = record.headers().lastHeader(name);

        assertNotNull(header, "Expected header: " + name);

        return new String(header.value(), StandardCharsets.UTF_8);
    }

    @Test
    void shouldAcknowledgeSuccessfulProcessing() throws Exception {

        AtomicInteger attempts = new AtomicInteger();

        startListener((record, acknowledgment) -> {

            attempts.incrementAndGet();

            acknowledgment.acknowledge();
        }, createErrorHandler());

        publish("valid-event");

        awaitCondition(() -> committedOffset() == 1L);

        assertEquals(1, attempts.get());

        assertEquals(0L, dltRecordCount());
    }

    @Test
    void shouldRecoverFromTemporaryFailure() throws Exception {

        AtomicInteger attempts = new AtomicInteger();

        startListener((record, acknowledgment) -> {

            int attempt = attempts.incrementAndGet();

            // Simulate a temporary database outage.
            // The third delivery succeeds.
            if (attempt <= 2) {

                throw new IllegalStateException("Temporary database failure");
            }

            acknowledgment.acknowledge();
        }, createErrorHandler());

        publish("temporary-failure");

        awaitCondition(() -> committedOffset() == 1L);

        assertEquals(3, attempts.get());

        assertEquals(0L, dltRecordCount());

        System.out.println("""
                
                ========================================
                    KAFKA TEMPORARY FAILURE RECOVERY
                ========================================
                Delivery attempts : 3
                Retry attempts    : 2
                Processing result : SUCCESS
                DLT records       : 0
                Committed offset  : 1
                ========================================
                """);
    }

    @Test
    void shouldSendPermanentFailureToDlt() throws Exception {

        AtomicInteger attempts = new AtomicInteger();

        startListener((record, acknowledgment) -> {

            attempts.incrementAndGet();

            // Simulate a failure that never recovers
            // within the configured retry budget.
            throw new IllegalStateException("Persistent processing failure");
        }, createErrorHandler());

        publish("permanent-failure");

        var deadLetter = readDeadLetter();

        awaitCondition(() -> committedOffset() == 1L);

        assertEquals(3, attempts.get());

        assertEquals("permanent-failure", deadLetter.value());

        assertEquals("ORD-001", deadLetter.key());

        assertEquals(topic, readStringHeader(deadLetter, KafkaHeaders.DLT_ORIGINAL_TOPIC));

        assertEquals(0, deadLetter.partition());

        assertEquals(1L, dltRecordCount());

        System.out.println("""
                
                ========================================
                    KAFKA PERMANENT FAILURE RECOVERY
                ========================================
                Delivery attempts : 3
                Retry attempts    : 2
                Processing result : FAILED
                DLT records       : 1
                Committed offset  : 1
                ========================================
                """);
    }

    @Test
    void shouldSkipRetriesForInvalidEvent() throws Exception {

        AtomicInteger attempts = new AtomicInteger();

        startListener((record, acknowledgment) -> {

            attempts.incrementAndGet();

            // Invalid event content cannot be fixed
            // by executing the same handler again.
            throw new InvalidEventException("Missing eventId");
        }, createErrorHandler());

        publish("invalid-event");

        var deadLetter = readDeadLetter();

        awaitCondition(() -> committedOffset() == 1L);

        assertEquals(1, attempts.get());

        assertEquals("invalid-event", deadLetter.value());

        assertEquals(1L, dltRecordCount());

        System.out.println("""
                
                ========================================
                    KAFKA NON-RETRYABLE EXCEPTION
                ========================================
                Delivery attempts : 1
                Retry attempts    : 0
                Exception         : InvalidEventException
                DLT records       : 1
                Committed offset  : 1
                ========================================
                """);
    }

    @Test
    void shouldContinueAfterRecoveringPoisonMessage() throws Exception {

        AtomicInteger poisonAttempts = new AtomicInteger();

        AtomicInteger successfulEvents = new AtomicInteger();

        startListener((record, acknowledgment) -> {

            if ("poison-event".equals(record.value())) {

                poisonAttempts.incrementAndGet();

                throw new InvalidEventException("Poison message");
            }

            successfulEvents.incrementAndGet();

            acknowledgment.acknowledge();
        }, createErrorHandler());

        // Both records are published to the same partition.
        // The second record must proceed after DLT recovery.
        publish("poison-event");

        publish("valid-event");

        awaitCondition(() -> committedOffset() == 2L);

        assertEquals(1, poisonAttempts.get());

        assertEquals(1, successfulEvents.get());

        assertEquals("poison-event", readDeadLetter().value());

        assertEquals(1L, dltRecordCount());

        System.out.println("""
                
                ========================================
                    KAFKA POISON MESSAGE RECOVERY
                ========================================
                Source records      : 2
                Poison attempts     : 1
                Successfully handled: 1
                DLT records         : 1
                Committed offset    : 2
                Partition blocked   : false
                ========================================
                """);
    }

    @Test
    void shouldNotCommitWhileDeadLetterRecoveryFails() throws Exception {

        AtomicBoolean allowRecovery = new AtomicBoolean(false);

        AtomicInteger recoveryAttempts = new AtomicInteger();

        CountDownLatch recoveryFailed = new CountDownLatch(1);

        CountDownLatch nextRecoveryEntered = new CountDownLatch(1);

        CountDownLatch resumeRecovery = new CountDownLatch(1);

        var configuration = new KafkaErrorHandlingConfiguration();

        // Wrap the real recoverer with a controlled failure.
        // Successful recovery still publishes to real Kafka.
        var recoverer = spy(configuration.deadLetterPublishingRecoverer(kafkaTemplate));

        doAnswer(invocation -> {

            int attempt = recoveryAttempts.incrementAndGet();

            if (!allowRecovery.get()) {

                if (attempt == 1) {

                    recoveryFailed.countDown();

                    throw new IllegalStateException("Simulated DLT publishing failure");
                }

                // Pause the next recovery attempt so the test
                // can inspect the source committed offset.
                nextRecoveryEntered.countDown();

                boolean resumed = resumeRecovery.await(15, TimeUnit.SECONDS);

                if (!resumed || !allowRecovery.get()) {

                    throw new IllegalStateException("DLT recovery is still unavailable");
                }
            }

            return invocation.callRealMethod();

        }).when(recoverer).accept(org.mockito.ArgumentMatchers.<ConsumerRecord<?, ?>>any(), org.mockito.ArgumentMatchers.<Consumer<?, ?>>any(), any(Exception.class));

        var errorHandler = configuration.kafkaErrorHandler(recoverer);

        try {

            startListener((record, acknowledgment) -> {

                throw new InvalidEventException("Invalid source event");
            }, errorHandler);

            publish("dlt-failure-event");

            assertTrue(recoveryFailed.await(10, TimeUnit.SECONDS));

            assertTrue(nextRecoveryEntered.await(15, TimeUnit.SECONDS));

            // Recovery has not succeeded yet.
            // The source offset must not advance.
            assertEquals(-1L, committedOffset());

            assertEquals(0L, dltRecordCount());

            // Simulate the recovery infrastructure becoming
            // available again.
            allowRecovery.set(true);

            resumeRecovery.countDown();

            var deadLetter = readDeadLetter();

            awaitCondition(() -> committedOffset() == 1L);

            assertEquals("dlt-failure-event", deadLetter.value());

            assertTrue(recoveryAttempts.get() >= 2);

            assertEquals(1L, dltRecordCount());

            System.out.println("""
                    
                    ========================================
                        KAFKA DLT RECOVERY FAILURE
                    ========================================
                    Initial DLT recovery : FAILED
                    Early offset commit  : false
                    Final DLT recovery   : SUCCESS
                    DLT records          : 1
                    Final offset         : 1
                    ========================================
                    """);

        } finally {

            // Always release the blocked recovery attempt,
            // including when an assertion fails.
            allowRecovery.set(true);

            resumeRecovery.countDown();
        }
    }
}
