package fstr.mock.flash_commerce.shared.messaging.lab;

import org.apache.kafka.clients.consumer.ConsumerRecord;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import org.springframework.kafka.annotation.KafkaListener;

import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
@ConditionalOnProperty(
        name = {"app.messaging.kafka.enabled", "app.messaging.kafka.lab.enabled"},
        havingValue = "true")
public class KafkaLabConsumer {

    private static final Logger log = LoggerFactory.getLogger(KafkaLabConsumer.class);

    private final JsonMapper jsonMapper;

    public KafkaLabConsumer(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    @KafkaListener(
            id = "kafkaLabListener",
            topics = "${app.messaging.kafka.lab.topic}",
            groupId = "${app.messaging.kafka.lab.group-id}")
    public void consume(ConsumerRecord<String, String> record) {
        JsonNode event = jsonMapper.readTree(record.value());
        log.info("""
                        
                        ========================================
                            KAFKA EVENT RECEIVED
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
                record.topic(),
                record.partition(),
                record.offset(),
                record.key(),
                event.path("eventId").asText(),
                event.path("eventType").asText(),
                event.path("payload"));
    }
}
