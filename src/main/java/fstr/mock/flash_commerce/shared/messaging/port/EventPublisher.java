package fstr.mock.flash_commerce.shared.messaging.port;

import fstr.mock.flash_commerce.shared.messaging.event.EventEnvelope;
import fstr.mock.flash_commerce.shared.messaging.event.PublishReceipt;

import java.util.concurrent.CompletionStage;

/**
 * Outbound messaging port.
 */
public interface EventPublisher {
    CompletionStage<PublishReceipt> publish(
            String destination,
            String key,
            EventEnvelope<?> event);
}