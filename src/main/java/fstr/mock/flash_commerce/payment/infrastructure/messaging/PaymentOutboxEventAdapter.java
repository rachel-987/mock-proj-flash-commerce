package fstr.mock.flash_commerce.payment.infrastructure.messaging;

import fstr.mock.flash_commerce.payment.application.event.PaymentFailedEvent;
import fstr.mock.flash_commerce.payment.application.event.PaymentSucceededEvent;
import fstr.mock.flash_commerce.payment.application.port.out.PaymentEventPort;

import fstr.mock.flash_commerce.shared.messaging.application.event.EventEnvelope;
import fstr.mock.flash_commerce.shared.messaging.outbox.application.service.OutboxService;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

/**
 * Records payment integration events using the
 * Transactional Outbox Pattern.
 * <p>
 * This adapter intentionally does not depend on
 * KafkaTemplate or Kafka broker availability.
 */
@Component
public class PaymentOutboxEventAdapter implements PaymentEventPort {

    private static final String AGGREGATE_TYPE = "Payment";

    private static final String SUCCEEDED_EVENT = "PaymentSucceeded";

    private static final String FAILED_EVENT = "PaymentFailed";

    private static final int EVENT_VERSION = 1;

    private final OutboxService outboxService;

    private final String paymentEventsTopic;

    public PaymentOutboxEventAdapter(

            OutboxService outboxService,

            @Value("${app.messaging.kafka.topics.payment-events:" + "flashcommerce.payment.events.v1}") String paymentEventsTopic

    ) {

        this.outboxService = outboxService;

        this.paymentEventsTopic = paymentEventsTopic;
    }

    @Override
    public void recordSucceeded(PaymentSucceededEvent event, Instant occurredAt) {

        // Use a stable identity for the payment transition.
        // Retrying the same transition must not generate
        // a different integration event identity.
        UUID eventId = createEventId(event.paymentId(), SUCCEEDED_EVENT);

        var envelope = new EventEnvelope<>(eventId, SUCCEEDED_EVENT, EVENT_VERSION,

                // Order identity is used as the Kafka key
                // to correlate events within the same saga.
                event.orderId().toString(),

                occurredAt, event);

        // OutboxService requires an existing transaction.
        // Payment state and the outgoing event therefore
        // participate in the same database transaction.
        outboxService.enqueue(AGGREGATE_TYPE, paymentEventsTopic, envelope);
    }

    @Override
    public void recordFailed(PaymentFailedEvent event, Instant occurredAt) {

        UUID eventId = createEventId(event.paymentId(), FAILED_EVENT);

        var envelope = new EventEnvelope<>(eventId, FAILED_EVENT, EVENT_VERSION, event.orderId().toString(), occurredAt, event);

        outboxService.enqueue(AGGREGATE_TYPE, paymentEventsTopic, envelope);
    }

    /**
     * Generate a deterministic event identity for a
     * definitive payment state transition.
     * <p>
     * This is valid for the current domain model because
     * a payment can reach each definitive outcome only
     * once during its lifecycle.
     * <p>
     * If multiple payment attempts or repeated transitions
     * are introduced later, include an attempt identity
     * or transition sequence in the event identity.
     */
    private UUID createEventId(UUID paymentId, String eventType) {

        String identity = "flashcommerce:payment:" + paymentId + ":" + eventType;

        return UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8));
    }
}
