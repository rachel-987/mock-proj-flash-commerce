package fstr.mock.flash_commerce.shared.messaging.lab;

import org.apache.kafka.clients.consumer.ConsumerRecord;

import org.apache.kafka.common.header.Header;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.kafka.support.KafkaHeaders;

import org.springframework.stereotype.Component;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * Observability-only dead letter consumer.
 * <p>
 * This listener records failure metadata for investigation.
 * It does not automatically replay failed business events.
 */
@Component
@ConditionalOnProperty(name = {"app.messaging.kafka.enabled", "app.messaging.kafka.lab.enabled"}, havingValue = "true")
public class KafkaLabDeadLetterConsumer {
    private static final Logger log = LoggerFactory.getLogger(KafkaLabDeadLetterConsumer.class);

    @KafkaListener(
            id = "kafkaLabDeadLetterListener",
            topics = "${app.messaging.kafka.lab.topic}.DLT",
            groupId = "${app.messaging.kafka.lab.group-id}.dlt")
    public void consume(ConsumerRecord<String, String> record, Acknowledgment acknowledgment) {

        // Spring Kafka adds the original source information
        // and exception details to dead-letter record headers.
        String originalTopic = readStringHeader(record, KafkaHeaders.DLT_ORIGINAL_TOPIC);

        Integer originalPartition = readIntegerHeader(record, KafkaHeaders.DLT_ORIGINAL_PARTITION);

        Long originalOffset = readLongHeader(record, KafkaHeaders.DLT_ORIGINAL_OFFSET);

        String exceptionType = readStringHeader(record, KafkaHeaders.DLT_EXCEPTION_FQCN);

        String exceptionMessage = readStringHeader(record, KafkaHeaders.DLT_EXCEPTION_MESSAGE);

        // Do not log the full event payload by default.
        // Real payment events may contain sensitive information.
        log.error("""
                
                ========================================
                    KAFKA DEAD LETTER EVENT
                ========================================
                DLT Topic          : {}
                DLT Partition      : {}
                DLT Offset         : {}
                Message Key        : {}
                Original Topic     : {}
                Original Partition : {}
                Original Offset    : {}
                Exception Type     : {}
                Exception Message  : {}
                ========================================
                """, record.topic(), record.partition(), record.offset(), record.key(), originalTopic, originalPartition, originalOffset, exceptionType, exceptionMessage);

        // This acknowledges the DLT observation only.
        // It does not mark the original business operation
        // as successfully completed.
        //
        // Kafka retains the DLT record according to the
        // configured retention policy.
        acknowledgment.acknowledge();
    }

    private String readStringHeader(ConsumerRecord<String, String> record, String name) {
        Header header = record.headers().lastHeader(name);

        if (header == null || header.value() == null) {
            return "N/A";
        }

        return new String(header.value(), StandardCharsets.UTF_8);
    }

    private Integer readIntegerHeader(ConsumerRecord<String, String> record, String name) {
        Header header = record.headers().lastHeader(name);

        if (header == null || header.value() == null || header.value().length != Integer.BYTES) {
            return null;
        }

        // Kafka stores partition metadata as binary integers.
        return ByteBuffer.wrap(header.value()).getInt();
    }

    private Long readLongHeader(ConsumerRecord<String, String> record, String name) {
        Header header = record.headers().lastHeader(name);

        if (header == null || header.value() == null || header.value().length != Long.BYTES) {
            return null;
        }

        // Kafka stores offset metadata as binary long values.
        return ByteBuffer.wrap(header.value()).getLong();
    }
}
