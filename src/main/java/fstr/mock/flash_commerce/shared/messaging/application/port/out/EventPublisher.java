package fstr.mock.flash_commerce.shared.messaging.application.port.out;

import fstr.mock.flash_commerce.shared.messaging.application.event.EventEnvelope;
import fstr.mock.flash_commerce.shared.messaging.application.event.PublishReceipt;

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