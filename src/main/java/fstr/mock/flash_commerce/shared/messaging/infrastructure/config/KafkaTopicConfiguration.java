package fstr.mock.flash_commerce.shared.messaging.infrastructure.config;

import org.apache.kafka.clients.admin.NewTopic;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import org.springframework.kafka.config.TopicBuilder;

/**
 * Topic declarations for the Kafka learning environment.
 * <p>
 * Production topic provisioning should be managed separately
 * through infrastructure configuration and access policies.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "app.messaging.kafka.enabled", havingValue = "true")
public class KafkaTopicConfiguration {

    private static final int PARTITION_COUNT = 3;

    private static final int REPLICATION_FACTOR = 1;

    @Bean
    @ConditionalOnProperty(name = "app.messaging.kafka.lab.enabled", havingValue = "true")
    public NewTopic labEventTopic(@Value("${app.messaging.kafka.lab.topic}") String topic) {

        return TopicBuilder.name(topic).partitions(PARTITION_COUNT).replicas(REPLICATION_FACTOR).build();
    }

    @Bean
    @ConditionalOnProperty(name = "app.messaging.kafka.lab.enabled", havingValue = "true")
    public NewTopic labDeadLetterTopic(@Value("${app.messaging.kafka.lab.topic}") String topic) {

        // Keep the same number of partitions as the source topic
        // because the recoverer preserves the original partition.
        return TopicBuilder.name(topic + ".DLT").partitions(PARTITION_COUNT).replicas(REPLICATION_FACTOR).build();
    }

    /**
     * Business topic for definitive payment outcomes.
     * <p>
     * Keep topic provisioning independent from event recording.
     * The application may enqueue events while Kafka is disabled.
     */
    @Bean
    public NewTopic paymentEventsTopic(@Value("${app.messaging.kafka.topics.payment-events}") String topic) {

        return TopicBuilder.name(topic).partitions(PARTITION_COUNT).replicas(REPLICATION_FACTOR).build();
    }

    /**
     * Dead letter topic for unrecoverable payment
     * consumer processing failures.
     */
    @Bean
    public NewTopic paymentEventsDeadLetterTopic(@Value("${app.messaging.kafka.topics.payment-events}") String topic) {

        return TopicBuilder.name(topic + ".DLT").partitions(PARTITION_COUNT).replicas(REPLICATION_FACTOR).build();
    }
}
