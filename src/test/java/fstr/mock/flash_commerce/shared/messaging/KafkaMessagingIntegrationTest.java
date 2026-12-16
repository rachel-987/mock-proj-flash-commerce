package fstr.mock.flash_commerce.shared.messaging;

import fstr.mock.flash_commerce.shared.messaging.application.event.EventEnvelope;
import fstr.mock.flash_commerce.shared.messaging.application.event.PublishReceipt;

import fstr.mock.flash_commerce.shared.messaging.infrastructure.kafka.KafkaEventPublisher;

import fstr.mock.flash_commerce.shared.messaging.lab.LabEventPayload;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;

import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;

import org.junit.jupiter.api.*;

import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;

import org.springframework.kafka.core.KafkaTemplate;

import org.springframework.kafka.test.EmbeddedKafkaBroker;

import org.springframework.kafka.test.context.EmbeddedKafka;

import org.springframework.kafka.test.utils.KafkaTestUtils;

import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import org.springframework.beans.factory.annotation.Autowired;

import org.springframework.context.annotation.Configuration;

import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;

import java.time.Duration;
import java.time.Instant;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@SpringJUnitConfig(KafkaMessagingIntegrationTest.TestConfig.class)
@EmbeddedKafka(partitions = 3, topics = "flashcommerce.integration.events.v1")
class KafkaMessagingIntegrationTest {

    private static final String TOPIC = "flashcommerce.integration.events.v1";

    @Configuration(proxyBeanMethods = false)
    static class TestConfig {
    }

    @Autowired
    private EmbeddedKafkaBroker broker;

    private DefaultKafkaProducerFactory<String, String> producerFactory;

    private KafkaTemplate<String, String> kafkaTemplate;

    private KafkaEventPublisher publisher;

    private JsonMapper jsonMapper;

    @BeforeEach
    void setUp() {

        Map<String, Object> producerProperties = KafkaTestUtils.producerProps(broker);

        producerProperties.put("acks", "all");

        producerProperties.put("enable.idempotence", true);

        producerFactory = new DefaultKafkaProducerFactory<>(
                producerProperties,
                new StringSerializer(),
                new StringSerializer());

        kafkaTemplate = new KafkaTemplate<>(producerFactory);

        jsonMapper = JsonMapper.builder().build();

        publisher = new KafkaEventPublisher(kafkaTemplate, jsonMapper);
    }

    @AfterEach
    void tearDown() {
        producerFactory.destroy();
    }

    private EventEnvelope<LabEventPayload> createEvent(String orderId) {
        LabEventPayload payload = new LabEventPayload(
                UUID.randomUUID(),
                new BigDecimal("12000000"),
                "VND",
                "SUCCEEDED");

        return EventEnvelope.create(
                "LabPaymentEvent",
                orderId,
                payload,
                Instant.now());
    }

    private Consumer<String, String> createConsumer(String groupId) {

        Map<String, Object> properties = KafkaTestUtils.consumerProps(broker, groupId, false);

        properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");

        return new DefaultKafkaConsumerFactory<>(
                properties,
                new StringDeserializer(),
                new StringDeserializer()).createConsumer();
    }

    private ConsumerRecord<String, String> findRecord(Consumer<String, String> consumer, UUID expectedEventId) {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();

        while (System.nanoTime() < deadline) {
            var records = consumer.poll(Duration.ofMillis(500));

            for (var record : records) {
                var json = jsonMapper.readTree(record.value());

                if (expectedEventId.toString().equals(json.path("eventId").asText())) {
                    return record;
                }
            }
        }

        throw new AssertionError("Expected event not received: " + expectedEventId);
    }

    @Test
    void shouldPublishAndConsumeJsonEvent() throws Exception {

        String orderId = UUID.randomUUID().toString();

        var event = createEvent(orderId);

        try (var consumer = createConsumer("json-test-" + UUID.randomUUID())) {
            broker.consumeFromAnEmbeddedTopic(consumer, TOPIC);

            PublishReceipt receipt = publisher.publish(TOPIC, orderId, event)
                    .toCompletableFuture()
                    .get(10, TimeUnit.SECONDS);

            var record = findRecord(consumer, event.eventId());

            assertEquals(orderId, record.key());

            assertEquals(receipt.partition(), record.partition());

            assertEquals(receipt.offset(), record.offset());

            var json = jsonMapper.readTree(record.value());

            assertEquals(event.eventId().toString(), json.path("eventId").asText());

            assertEquals("VND", json.path("payload").path("currency").asText());

            consumer.commitSync();

            System.out.println("""
                    
                    ========================================
                        KAFKA PRODUCER CONSUMER TEST
                    ========================================
                    Topic     : %s
                    Partition : %d
                    Offset    : %d
                    Key       : %s
                    Event ID  : %s
                    JSON valid: true
                    ========================================
                    """.formatted(
                    record.topic(),
                    record.partition(),
                    record.offset(),
                    record.key(),
                    event.eventId()));
        }
    }

    @Test
    void shouldRouteSameKeyToSamePartition() throws Exception {

        String orderId = UUID.randomUUID().toString();

        List<PublishReceipt> receipts = new ArrayList<>();

        for (int i = 0; i < 10; i++) {
            receipts.add(publisher.publish(TOPIC, orderId, createEvent(orderId))
                    .toCompletableFuture()
                    .get(10, TimeUnit.SECONDS));
        }

        long uniquePartitions = receipts.stream().map(PublishReceipt::partition).distinct().count();

        assertEquals(1, uniquePartitions);

        for (int i = 1; i < receipts.size(); i++) {
            assertTrue(receipts.get(i).offset() > receipts.get(i - 1).offset());
        }

        System.out.println("""
                
                ========================================
                    KAFKA MESSAGE KEY ORDERING TEST
                ========================================
                Messages published : 10
                Unique partitions  : %d
                Target partition   : %d
                First offset       : %d
                Last offset        : %d
                Increasing offsets : true
                ========================================
                """.formatted(
                uniquePartitions,
                receipts.getFirst().partition(),
                receipts.getFirst().offset(),
                receipts.getLast().offset()));
    }

    @Test
    void shouldDeliverSameEventToDifferentConsumerGroups() throws Exception {

        String orderId = UUID.randomUUID().toString();

        var event = createEvent(orderId);

        try (var orderConsumer = createConsumer("order-test-" + UUID.randomUUID());

             var notificationConsumer = createConsumer("notification-test-" + UUID.randomUUID())) {

            broker.consumeFromAnEmbeddedTopic(orderConsumer, TOPIC);

            broker.consumeFromAnEmbeddedTopic(notificationConsumer, TOPIC);

            publisher.publish(TOPIC, orderId, event)
                    .toCompletableFuture()
                    .get(10, TimeUnit.SECONDS);

            var first = findRecord(orderConsumer, event.eventId());

            var second = findRecord(notificationConsumer, event.eventId());

            assertEquals(first.key(), second.key());

            assertEquals(first.value(), second.value());

            assertEquals(first.partition(), second.partition());

            assertEquals(first.offset(), second.offset());

            orderConsumer.commitSync();

            notificationConsumer.commitSync();

            System.out.println("""
                    
                    ========================================
                        KAFKA MULTIPLE GROUPS TEST
                    ========================================
                    Event published       : 1
                    Consumer groups       : 2
                    Order received        : true
                    Notification received : true
                    Same event received   : true
                    ========================================
                    """);
        }
    }

    @Test
    void shouldDemonstrateBusinessDuplicateEvents() throws Exception {

        String orderId = UUID.randomUUID().toString();

        var event = createEvent(orderId);

        PublishReceipt first = publisher.publish(TOPIC, orderId, event)
                .toCompletableFuture()
                .get(10, TimeUnit.SECONDS);

        PublishReceipt second = publisher.publish(TOPIC, orderId, event)
                .toCompletableFuture()
                .get(10, TimeUnit.SECONDS);

        assertEquals(first.partition(), second.partition());

        assertTrue(second.offset() > first.offset());

        System.out.println("""
                
                ========================================
                    KAFKA BUSINESS DUPLICATE TEST
                ========================================
                Producer idempotence : enabled
                Business event IDs   : 1
                Publish calls        : 2
                First offset         : %d
                Second offset        : %d
                Duplicate records    : accepted
                Inbox required       : true
                ========================================
                """.formatted(
                first.offset(),
                second.offset()));
    }
}
