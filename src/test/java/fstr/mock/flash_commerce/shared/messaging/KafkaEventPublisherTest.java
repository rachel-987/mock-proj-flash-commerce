package fstr.mock.flash_commerce.shared.messaging;

import fstr.mock.flash_commerce.shared.messaging.application.event.EventEnvelope;
import fstr.mock.flash_commerce.shared.messaging.application.event.PublishReceipt;
import fstr.mock.flash_commerce.shared.messaging.infrastructure.kafka.KafkaEventPublisher;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;

import org.apache.kafka.common.TopicPartition;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.mockito.ArgumentCaptor;

import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.Map;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class KafkaEventPublisherTest {

    private static final String TOPIC = "flashcommerce.test.events.v1";

    private static final String KEY = "ORD-001";

    private KafkaTemplate<String, String> kafkaTemplate;

    private JsonMapper jsonMapper;

    private KafkaEventPublisher publisher;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        kafkaTemplate = mock(KafkaTemplate.class);
        jsonMapper = JsonMapper.builder().build();
        publisher = new KafkaEventPublisher(
                kafkaTemplate,
                jsonMapper);
    }

    private EventEnvelope<Map<String, String>> createEvent() {
        return EventEnvelope.create(
                "LabPaymentEvent",
                KEY,
                Map.of("status", "SUCCEEDED"),
                Instant.parse("2026-12-13T10:00:00Z"));
    }

    @Test
    void shouldPublishEventAndReturnMetadata() throws Exception {

        var event = createEvent();

        RecordMetadata metadata = new RecordMetadata(
                new TopicPartition(TOPIC, 1),
                10L,
                0,
                System.currentTimeMillis(),
                0,
                0);

        SendResult<String, String> result = new SendResult<>(
                new ProducerRecord<>(TOPIC, KEY, "{}"),
                metadata);

        when(kafkaTemplate.send(eq(TOPIC), eq(KEY), anyString())).thenReturn(
                CompletableFuture.completedFuture(result));

        PublishReceipt receipt = publisher.publish(TOPIC, KEY, event)
                .toCompletableFuture()
                .get(5, TimeUnit.SECONDS);

        assertAll(
                () -> assertEquals(TOPIC, receipt.destination()),
                () -> assertEquals(1, receipt.partition()),
                () -> assertEquals(10L, receipt.offset()));

        ArgumentCaptor<String> jsonCaptor = ArgumentCaptor.forClass(String.class);

        verify(kafkaTemplate).send(
                eq(TOPIC),
                eq(KEY),
                jsonCaptor.capture());

        var json = jsonMapper.readTree(jsonCaptor.getValue());

        assertEquals(
                event.eventId().toString(),
                json.path("eventId").asText());

        assertEquals(KEY, json.path("aggregateId").asText());

        assertEquals("SUCCEEDED", json.path("payload").path("status").asText());
    }

    @Test
    void shouldPropagateAsynchronousPublishFailure() {

        RuntimeException failure = new RuntimeException("Simulated broker failure");

        when(kafkaTemplate.send(eq(TOPIC), eq(KEY), anyString())).thenReturn(
                CompletableFuture.failedFuture(failure));

        ExecutionException ex = assertThrows(
                ExecutionException.class,
                () -> publisher
                        .publish(TOPIC, KEY, createEvent())
                        .toCompletableFuture()
                        .get(5, TimeUnit.SECONDS));

        assertSame(failure, ex.getCause());
    }

    @Test
    void shouldPropagateSynchronousPublishFailure() {

        RuntimeException failure = new RuntimeException("Producer unavailable");

        when(kafkaTemplate.send(eq(TOPIC), eq(KEY), anyString())).thenThrow(failure);

        ExecutionException ex = assertThrows(
                ExecutionException.class,

                () -> publisher
                        .publish(TOPIC, KEY, createEvent())
                        .toCompletableFuture()
                        .get(5, TimeUnit.SECONDS));

        assertSame(failure, ex.getCause());
    }

    @Test
    void shouldRejectBlankMessageKey() {
        assertThrows(
                IllegalArgumentException.class,
                () -> publisher.publish(TOPIC, " ", createEvent()));

        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void shouldRejectBlankDestination() {

        assertThrows(
                IllegalArgumentException.class,
                () -> publisher.publish("", KEY, createEvent()));

        verifyNoInteractions(kafkaTemplate);
    }
}
