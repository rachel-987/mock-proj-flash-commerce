package fstr.mock.flash_commerce.shared.messaging.outbox.application.service;

import fstr.mock.flash_commerce.shared.messaging.application.event.EventEnvelope;
import fstr.mock.flash_commerce.shared.messaging.outbox.domain.model.OutboxEvent;
import fstr.mock.flash_commerce.shared.messaging.outbox.application.port.out.OutboxRepository;

import org.springframework.stereotype.Service;

import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

/**
 * Records durable integration events inside the caller's
 * existing business transaction.
 *
 * This service never contacts Kafka directly.
 * Broker availability must not determine whether the
 * business transaction can record an outgoing event.
 */
@Service
public class OutboxService {

    private final OutboxRepository outboxRepository;

    private final JsonMapper jsonMapper;

    public OutboxService(OutboxRepository outboxRepository, JsonMapper jsonMapper) {
        this.outboxRepository = outboxRepository;

        this.jsonMapper = jsonMapper;
    }

    /**
     * Append a serialized event snapshot to the outbox.
     *
     * The business update and outbox insertion must be
     * committed or rolled back together.
     *
     * @param aggregateType logical aggregate category
     * @param destination target messaging destination
     * @param envelope stable event identity and payload
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public OutboxEvent enqueue(
            String aggregateType,
            String destination,
            EventEnvelope<?> envelope
    ) {

        Objects.requireNonNull(envelope, "envelope");

        // Serialize once, at the time the event is recorded.
        //
        // Future publisher retries must send this exact
        // serialized snapshot instead of querying the latest
        // aggregate state and rebuilding the event.
        String serializedEvent = jsonMapper.writeValueAsString(envelope);

        // PostgreSQL timestamps use microsecond precision.
        // Truncation also makes persistence tests deterministic.
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);

        OutboxEvent event = OutboxEvent.create(
                envelope.eventId(),
                aggregateType,
                envelope.aggregateId(),
                envelope.eventType(),
                envelope.eventVersion(),
                destination,

                // Use aggregate identity as the message key.
                // For the future payment integration, the
                // envelope identity will represent the order.
                envelope.aggregateId(),

                serializedEvent,
                now
        );

        // Do not catch persistence or serialization errors.
        // Failure must propagate and allow the caller's
        // business transaction to roll back.
        return outboxRepository.append(event);
    }
}