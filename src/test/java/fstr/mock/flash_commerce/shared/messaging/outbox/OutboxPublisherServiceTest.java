package fstr.mock.flash_commerce.shared.messaging.outbox;

import fstr.mock.flash_commerce.shared.messaging.application.event.PublishReceipt;
import fstr.mock.flash_commerce.shared.messaging.outbox.domain.model.OutboxClaim;
import fstr.mock.flash_commerce.shared.messaging.outbox.application.port.out.OutboxWorkerRepository;
import fstr.mock.flash_commerce.shared.messaging.outbox.application.service.OutboxPublisherService;
import fstr.mock.flash_commerce.shared.messaging.application.port.out.RawEventPublisher;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.time.Instant;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for outbox publication orchestration.
 * <p>
 * Database and Kafka are represented by outbound ports.
 * Tests focus on operation ordering, failure handling
 * and acknowledgment requirements.
 */
class OutboxPublisherServiceTest {

    private static final String TOPIC = "flashcommerce.payment.events.v1";

    private static final String KEY = "ORD-001";

    private static final String PAYLOAD = """
            {
              "eventType": "PaymentSucceeded",
              "eventVersion": 1
            }
            """;

    private static final Duration LEASE = Duration.ofSeconds(90);

    private static final int MAX_ATTEMPTS = 5;

    private OutboxWorkerRepository repository;

    private RawEventPublisher publisher;

    private OutboxPublisherService service;

    private UUID eventId;

    private UUID token;

    @BeforeEach
    void setUp() {

        repository = mock(OutboxWorkerRepository.class);

        publisher = mock(RawEventPublisher.class);

        eventId = UUID.randomUUID();

        token = UUID.randomUUID();

        service = new OutboxPublisherService(repository, publisher, TOPIC, LEASE, Duration.ofMillis(100), MAX_ATTEMPTS);
    }

    private OutboxClaim createClaim(int attempt) {

        return new OutboxClaim(eventId, TOPIC, KEY, PAYLOAD, attempt, token, Instant.now().plus(LEASE));
    }

    private void mockClaim(int attempt) {

        when(repository.claimNext(TOPIC, LEASE, MAX_ATTEMPTS)).thenReturn(Optional.of(createClaim(attempt)));
    }

    private void mockSuccessfulPublication() {

        when(publisher.publish(TOPIC, KEY, PAYLOAD)).thenReturn(CompletableFuture.completedFuture(new PublishReceipt(TOPIC, 0, 10L)));
    }

    @Test
    void shouldReturnFalseWhenNoEventIsAvailable() {

        when(repository.claimNext(TOPIC, LEASE, MAX_ATTEMPTS)).thenReturn(Optional.empty());

        assertFalse(service.publishNext());

        verifyNoInteractions(publisher);

        verify(repository, never()).markPublished(any(), any());
    }

    @Test
    void shouldPublishExactStoredPayload() {

        mockClaim(1);

        mockSuccessfulPublication();

        when(repository.markPublished(eventId, token)).thenReturn(true);

        assertTrue(service.publishNext());

        // Verify that the stored JSON is sent directly.
        // No envelope reconstruction or serialization.
        verify(publisher).publish(TOPIC, KEY, PAYLOAD);

        verify(repository).markPublished(eventId, token);
    }

    @Test
    void shouldMarkPublishedOnlyAfterSuccessfulSend() {

        mockClaim(1);

        mockSuccessfulPublication();

        when(repository.markPublished(eventId, token)).thenReturn(true);

        assertTrue(service.publishNext());

        var order = inOrder(repository, publisher);

        order.verify(repository).claimNext(TOPIC, LEASE, MAX_ATTEMPTS);

        order.verify(publisher).publish(TOPIC, KEY, PAYLOAD);

        order.verify(repository).markPublished(eventId, token);
    }

    @Test
    void shouldScheduleRetryAfterPublicationFailure() {

        mockClaim(1);

        when(publisher.publish(TOPIC, KEY, PAYLOAD)).thenReturn(CompletableFuture.failedFuture(new IllegalStateException("Broker unavailable")));

        assertTrue(service.publishNext());

        verify(repository, never()).markPublished(any(), any());

        verify(repository).markPublicationFailed(eventId, token, "IllegalStateException", Duration.ofSeconds(1), MAX_ATTEMPTS);
    }

    @Test
    void shouldIncreaseRetryDelayWithAttemptCount() {

        mockClaim(3);

        when(publisher.publish(TOPIC, KEY, PAYLOAD)).thenReturn(CompletableFuture.failedFuture(new IllegalStateException("Temporary failure")));

        service.publishNext();

        // Attempt 3 uses exponential backoff of 4 seconds.
        verify(repository).markPublicationFailed(eventId, token, "IllegalStateException", Duration.ofSeconds(4), MAX_ATTEMPTS);
    }

    @Test
    void shouldKeepClaimWhenAcknowledgmentTimesOut() {

        mockClaim(1);

        // This future never completes during the test.
        // The actual broker outcome remains unknown.
        when(publisher.publish(TOPIC, KEY, PAYLOAD)).thenReturn(new CompletableFuture<>());

        assertTrue(service.publishNext());

        // Do not mark the event as published or release
        // it for immediate retry after an ambiguous timeout.
        verify(repository, never()).markPublished(any(), any());

        verify(repository, never()).markPublicationFailed(any(), any(), anyString(), any(), anyInt());
    }

    @Test
    void shouldNotTreatDatabaseFailureAsKafkaFailure() {

        mockClaim(1);

        mockSuccessfulPublication();

        when(repository.markPublished(eventId, token)).thenThrow(new IllegalStateException("Database unavailable after Kafka ACK"));

        assertThrows(IllegalStateException.class, service::publishNext);

        // Kafka already acknowledged the event.
        // Do not classify the database failure as a
        // producer send failure.
        verify(repository, never()).markPublicationFailed(any(), any(), anyString(), any(), anyInt());
    }

    @Test
    void shouldIgnoreStaleWorkerCompletion() {

        mockClaim(1);

        mockSuccessfulPublication();

        // Another worker has already replaced the claim.
        when(repository.markPublished(eventId, token)).thenReturn(false);

        assertTrue(service.publishNext());

        // No unconditional update or retry should be issued.
        verify(repository, never()).markPublicationFailed(any(), any(), anyString(), any(), anyInt());
    }

    @Test
    void shouldRejectPublicationInsideActiveTransaction() {

        // Simulate a transaction already owned by the caller.
        TransactionSynchronizationManager.setActualTransactionActive(true);

        try {

            assertThrows(IllegalStateException.class, service::publishNext);

            verifyNoInteractions(repository, publisher);

        } finally {

            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    @Test
    void shouldStopBatchWhenQueueBecomesEmpty() {

        when(repository.claimNext(TOPIC, LEASE, MAX_ATTEMPTS)).thenReturn(Optional.of(createClaim(1)), Optional.empty());

        mockSuccessfulPublication();

        when(repository.markPublished(eventId, token)).thenReturn(true);

        int attempted = service.publishBatch(10);

        assertEquals(1, attempted);

        verify(repository, times(2)).claimNext(TOPIC, LEASE, MAX_ATTEMPTS);

        verify(publisher, times(1)).publish(TOPIC, KEY, PAYLOAD);
    }
}
