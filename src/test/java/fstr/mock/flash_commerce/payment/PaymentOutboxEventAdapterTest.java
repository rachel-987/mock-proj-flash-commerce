package fstr.mock.flash_commerce.payment;

import fstr.mock.flash_commerce.payment.application.event.PaymentFailedEvent;
import fstr.mock.flash_commerce.payment.application.event.PaymentSucceededEvent;
import fstr.mock.flash_commerce.payment.infrastructure.messaging.PaymentOutboxEventAdapter;

import fstr.mock.flash_commerce.shared.messaging.application.event.EventEnvelope;
import fstr.mock.flash_commerce.shared.messaging.outbox.application.service.OutboxService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PaymentOutboxEventAdapterTest {

    private static final String TOPIC = "flashcommerce.payment.events.v1";

    private static final Instant NOW = Instant.parse("2026-12-13T15:00:00Z");

    private final UUID paymentId = UUID.randomUUID();

    private final UUID orderId = UUID.randomUUID();

    private OutboxService outboxService;

    private PaymentOutboxEventAdapter adapter;

    @BeforeEach
    void setUp() {

        // Mock only the outbound outbox dependency.
        // The event mapping logic remains real.
        outboxService = mock(OutboxService.class);

        adapter = new PaymentOutboxEventAdapter(outboxService, TOPIC);
    }

    private PaymentSucceededEvent successEvent() {

        return new PaymentSucceededEvent(paymentId, orderId, new BigDecimal("12000000"), "VND", "GW-001");
    }

    private PaymentFailedEvent failedEvent() {

        return new PaymentFailedEvent(paymentId, orderId, new BigDecimal("12000000"), "VND", "INSUFFICIENT_FUNDS");
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private ArgumentCaptor<EventEnvelope<?>> captor() {

        // Java generic types are erased at runtime.
        // Capture the envelope and inspect its payload.
        return (ArgumentCaptor) ArgumentCaptor.forClass(EventEnvelope.class);
    }

    @Test
    void shouldRecordPaymentSucceededEvent() {

        var event = successEvent();

        adapter.recordSucceeded(event, NOW);

        var captor = captor();

        verify(outboxService).enqueue(eq("Payment"), eq(TOPIC), captor.capture());

        var envelope = captor.getValue();

        assertAll(() -> assertEquals("PaymentSucceeded", envelope.eventType()), () -> assertEquals(orderId.toString(), envelope.aggregateId()), () -> assertEquals(1, envelope.eventVersion()), () -> assertEquals(NOW, envelope.occurredAt()), () -> assertEquals(event, envelope.payload()));
    }

    @Test
    void shouldRecordPaymentFailedEvent() {

        var event = failedEvent();

        adapter.recordFailed(event, NOW);

        var captor = captor();

        verify(outboxService).enqueue(eq("Payment"), eq(TOPIC), captor.capture());

        var envelope = captor.getValue();

        assertEquals("PaymentFailed", envelope.eventType());

        assertEquals(event, envelope.payload());

        assertEquals(orderId.toString(), envelope.aggregateId());
    }

    @Test
    void shouldGenerateStableEventIdentity() {

        var event = successEvent();

        // Simulate rebuilding the same integration event
        // during an application-level retry.
        adapter.recordSucceeded(event, NOW);

        adapter.recordSucceeded(event, NOW);

        var captor = captor();

        verify(outboxService, times(2)).enqueue(eq("Payment"), eq(TOPIC), captor.capture());

        var envelopes = captor.getAllValues();

        assertEquals(envelopes.get(0).eventId(), envelopes.get(1).eventId());
    }

    @Test
    void shouldGenerateDifferentIdentityForDifferentEventTypes() {

        // Compare event identities only.
        // These contradictory outcomes are not valid
        // transitions for the same real payment.
        adapter.recordSucceeded(successEvent(), NOW);

        adapter.recordFailed(failedEvent(), NOW);

        var captor = captor();

        verify(outboxService, times(2)).enqueue(eq("Payment"), eq(TOPIC), captor.capture());

        var events = captor.getAllValues();

        assertNotEquals(events.get(0).eventId(), events.get(1).eventId());
    }

    @Test
    void shouldGenerateDifferentIdentityForDifferentPayments() {

        var first = successEvent();

        var second = new PaymentSucceededEvent(UUID.randomUUID(), orderId, first.amount(), first.currency(), "GW-002");

        adapter.recordSucceeded(first, NOW);

        adapter.recordSucceeded(second, NOW);

        var captor = captor();

        verify(outboxService, times(2)).enqueue(eq("Payment"), eq(TOPIC), captor.capture());

        assertNotEquals(captor.getAllValues().get(0).eventId(), captor.getAllValues().get(1).eventId());
    }

    @Test
    void shouldPropagateOutboxFailure() {

        RuntimeException failure = new IllegalStateException("Outbox insertion failed");

        when(outboxService.enqueue(anyString(), anyString(), any())).thenThrow(failure);

        // The adapter must never swallow persistence
        // failures because the caller must roll back TX2.
        var exception = assertThrows(IllegalStateException.class, () -> adapter.recordSucceeded(successEvent(), NOW));

        assertSame(failure, exception);
    }

    @Test
    void shouldRejectSuccessfulEventWithoutGatewayTransactionId() {

        assertThrows(IllegalArgumentException.class, () -> new PaymentSucceededEvent(paymentId, orderId, new BigDecimal("12000000"), "VND", null));

        verifyNoInteractions(outboxService);
    }

    @Test
    void shouldRejectFailedEventWithoutFailureReason() {

        assertThrows(IllegalArgumentException.class, () -> new PaymentFailedEvent(paymentId, orderId, new BigDecimal("12000000"), "VND", ""));

        verifyNoInteractions(outboxService);
    }
}
