package fstr.mock.flash_commerce.order.infrastructure.messaging;

import fstr.mock.flash_commerce.order.application.service.OrderService;
import fstr.mock.flash_commerce.shared.messaging.exception.InvalidEventException;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.UUID;

/**
 * Inbound adapter for the payment outcome choreography.
 * <p>
 * Payment commits its own result and outbox first. This adapter applies
 * the outcome to Order and its reservations in a separate transaction.
 * OrderService owns state-machine checks and pessimistic locking.
 */
@Component
@ConditionalOnProperty(name = {"app.saga.enabled", "app.messaging.kafka.enabled"}, havingValue = "true")
public class PaymentSagaConsumer {
    private static final Logger log = LoggerFactory.getLogger(PaymentSagaConsumer.class);

    private final OrderService orderService;
    private final JsonMapper jsonMapper;
    private final TransactionTemplate transactions;

    public PaymentSagaConsumer(OrderService orderService, JsonMapper jsonMapper,
                               PlatformTransactionManager transactionManager) {
        this.orderService = orderService;
        this.jsonMapper = jsonMapper;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    @KafkaListener(id = "paymentSagaListener",
            topics = "${app.messaging.kafka.topics.payment-events:flashcommerce.payment.events.v1}",
            groupId = "${app.saga.group-id:flashcommerce.order-saga.v1}",
            autoStartup = "${app.saga.listener-auto-startup:true}")
    public void consume(ConsumerRecord<String, String> record, Acknowledgment acknowledgment) {
        var event = decode(record);

        // REQUIRED must own a new local transaction, not join an outer one.
        // Otherwise executeWithoutResult could return before the actual commit.
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Saga listener requires no outer transaction");
        }

        transactions.executeWithoutResult(status -> {
            // Both methods lock the order, check terminal state and update
            // Order, Inventory and FlashSale in this same local transaction.
            // Duplicate outcomes become no-ops after the first successful commit.
            switch (event.type()) {
                case "PaymentSucceeded" -> orderService.completePayment(event.orderId());
                case "PaymentFailed" -> orderService.failPayment(event.orderId());
                default -> throw new InvalidEventException("Unsupported payment outcome");
            }
        });

        // MANUAL_IMMEDIATE: acknowledge only after the database transaction
        // commits. If the commit fails, let the existing Kafka error handler
        // retry or route the record to DLT. Never swallow the exception.
        acknowledgment.acknowledge();
        log.info("Payment outcome applied or already applied: eventId={}, orderId={}, type={}, offset={}",
                event.eventId(), event.orderId(), event.type(), record.offset());
    }

    private PaymentOutcome decode(ConsumerRecord<String, String> record) {
        try {
            JsonNode root = jsonMapper.readTree(record.value());
            if (root == null || !root.isObject()) {
                throw new InvalidEventException("Event must be a JSON object");
            }
            UUID eventId = UUID.fromString(requiredText(root, "eventId"));
            String type = requiredText(root, "eventType");
            if (!"PaymentSucceeded".equals(type) && !"PaymentFailed".equals(type)) {
                throw new InvalidEventException("Unsupported payment event type: " + type);
            }
            var version = root.path("eventVersion");
            if (!version.isIntegralNumber() || version.intValue() != 1) {
                throw new InvalidEventException("Unsupported payment event version");
            }
            Instant.parse(requiredText(root, "occurredAt"));
            UUID aggregateId = UUID.fromString(requiredText(root, "aggregateId"));
            JsonNode payload = root.path("payload");
            if (!payload.isObject()) {
                throw new InvalidEventException("Payment payload must be an object");
            }
            UUID.fromString(requiredText(payload, "paymentId"));
            UUID orderId = UUID.fromString(requiredText(payload, "orderId"));
            // The existing envelope uses orderId as its routing identity.
            if (!aggregateId.equals(orderId) || !orderId.toString().equals(record.key())) {
                throw new InvalidEventException("Payment event routing identity mismatch");
            }
            var amount = payload.path("amount");
            if (!amount.isNumber() || amount.decimalValue().signum() <= 0
                    || !"VND".equals(requiredText(payload, "currency"))) {
                throw new InvalidEventException("Invalid payment amount or currency");
            }
            requiredText(payload, "PaymentSucceeded".equals(type)
                    ? "gatewayTransactionId" : "failureReason");
            return new PaymentOutcome(eventId, orderId, type);
        } catch (InvalidEventException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            // Invalid envelopes are permanent errors; the existing Kafka
            // error handler must not repeatedly retry them as transient errors.
            throw new InvalidEventException("Invalid payment event", ex);
        }
    }

    private String requiredText(JsonNode node, String name) {
        var value = node.path(name);
        if (!value.isTextual() || value.asText().isBlank()) {
            throw new InvalidEventException("Missing or invalid field: " + name);
        }
        return value.asText();
    }

    private record PaymentOutcome(UUID eventId, UUID orderId, String type) {
    }
}
