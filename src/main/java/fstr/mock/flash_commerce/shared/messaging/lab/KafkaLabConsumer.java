package fstr.mock.flash_commerce.shared.messaging.lab;

import org.apache.kafka.clients.consumer.ConsumerRecord;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

/**
 * Inbound Kafka adapter.
 * <p>
 * Responsibilities:
 * 1. Receive Kafka records.
 * 2. Delegate processing to the application handler.
 * 3. Acknowledge successfully processed records.
 * <p>
 * Business rules and retry decisions do not belong here.
 */
@Component
@ConditionalOnProperty(
        name = {"app.messaging.kafka.enabled", "app.messaging.kafka.lab.enabled"},
        havingValue = "true")
public class KafkaLabConsumer {

    private static final Logger log = LoggerFactory.getLogger(KafkaLabConsumer.class);

    private final KafkaLabEventHandler eventHandler;

    public KafkaLabConsumer(KafkaLabEventHandler eventHandler) {
        this.eventHandler = eventHandler;
    }

    @KafkaListener(
            id = "kafkaLabListener",
            topics = "${app.messaging.kafka.lab.topic}",
            groupId = "${app.messaging.kafka.lab.group-id}")
    public void consume(ConsumerRecord<String, String> record, Acknowledgment acknowledgment) {

        log.info("Processing Kafka record: topic={}, partition={}, offset={}, key={}",
                record.topic(),
                record.partition(),
                record.offset(),
                record.key());

        // Do not catch and swallow processing exceptions.
        // Spring Kafka must receive the exception to apply
        // its configured retry and dead-letter policy.
        eventHandler.handle(record.key(), record.value());

        // Acknowledge only after processing succeeds.
        //
        // In a real transactional handler, the database
        // transaction must commit before this line executes.
        acknowledgment.acknowledge();

        log.info("Kafka record acknowledged: topic={}, partition={}, nextOffset={}",
                record.topic(),
                record.partition(),
                record.offset() + 1);
    }
}
