package fstr.mock.flash_commerce.shared.messaging.lab;

import org.apache.kafka.clients.consumer.ConsumerRecord;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
@ConditionalOnProperty(name = {"app.messaging.kafka.enabled", "app.messaging.kafka.lab.enabled"}, havingValue = "true")
public class KafkaLabConsumer {

    private static final Logger log = LoggerFactory.getLogger(KafkaLabConsumer.class);

    private final JsonMapper jsonMapper;

    public KafkaLabConsumer(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    @KafkaListener(id = "kafkaLabListener", topics = "${app.messaging.kafka.lab.topic}", groupId = "${app.messaging.kafka.lab.group-id}")
    public void consume(ConsumerRecord<String, String> record, Acknowledgment acknowledgment) {

        // Step 1: Deserialize the incoming event.
        JsonNode event = jsonMapper.readTree(record.value());

        // Step 2: Validate required event metadata.
        String eventId = event.path("eventId").asText();

        String eventType = event.path("eventType").asText();

        if (eventId == null || eventId.isBlank()) {
            throw new IllegalArgumentException("Missing eventId");
        }

        if (eventType == null || eventType.isBlank()) {
            throw new IllegalArgumentException("Missing eventType");
        }

        // Step 3: Simulate successful business processing.
        // A real transactional handler will be added
        // when implementing the Inbox Pattern.

        log.info("""
                        
                        ========================================
                            KAFKA EVENT PROCESSED
                        ========================================
                        Topic     : {}
                        Partition : {}
                        Offset    : {}
                        Key       : {}
                        Event ID  : {}
                        Event Type: {}
                        Payload   : {}
                        ========================================
                        """,

                record.topic(), record.partition(), record.offset(), record.key(), eventId, eventType, event.path("payload"));

        // Step 4: Acknowledge only after processing succeeds.
        acknowledgment.acknowledge();

        log.info("Event acknowledged: eventId={}, partition={}, nextOffset={}", eventId, record.partition(), record.offset() + 1);
    }
}
