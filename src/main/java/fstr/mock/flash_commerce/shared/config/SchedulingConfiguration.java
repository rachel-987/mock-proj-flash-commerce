package fstr.mock.flash_commerce.shared.config;

import org.springframework.boot.autoconfigure.condition
        .ConditionalOnProperty;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

// @ConditionalOnProperty: có thể bật hoặc tắt Scheduler bằng configuration.
@Configuration
@EnableScheduling
@ConditionalOnProperty(
        name = "app.scheduling.enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class SchedulingConfiguration {
}