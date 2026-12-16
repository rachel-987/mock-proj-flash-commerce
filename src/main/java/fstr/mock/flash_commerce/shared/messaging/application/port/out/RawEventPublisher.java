package fstr.mock.flash_commerce.shared.messaging.application.port.out;

import fstr.mock.flash_commerce.shared.messaging.application.event.PublishReceipt;

import java.util.concurrent.CompletionStage;

/**
 * Outbound port for publishing an already serialized event.
 * <p>
 * Unlike EventPublisher, this port must not serialize an
 * EventEnvelope again.
 * <p>
 * Outbox publication must preserve the exact payload and
 * event identity recorded during the business transaction.
 */
public interface RawEventPublisher {

    CompletionStage<PublishReceipt> publish(String destination, String key, String payload);
}
