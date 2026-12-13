package fstr.mock.flash_commerce.shared.messaging.config;

import org.apache.kafka.clients.admin.NewTopic;

import org.springframework.beans.factory.annotation.Value;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import org.springframework.kafka.config.TopicBuilder;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "app.messaging.kafka.enabled", havingValue = "true")
public class KafkaTopicConfiguration {

    @Bean
    @ConditionalOnProperty(name = "app.messaging.kafka.lab.enabled", havingValue = "true")
    public NewTopic labEventTopic(@Value("${app.messaging.kafka.lab.topic}") String topic) {
        return TopicBuilder
                .name(topic)
                .partitions(3)
                .replicas(1)
                .build();
    }
}
