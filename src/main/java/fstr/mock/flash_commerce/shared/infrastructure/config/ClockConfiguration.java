package fstr.mock.flash_commerce.shared.infrastructure.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.Duration;

@Configuration
public class ClockConfiguration {

    /**
     * Provide a UTC clock with microsecond precision
     * to align application-generated timestamps
     * with PostgreSQL timestamp precision.
     */
    @Bean
    public Clock clock() {

        return Clock.tick(
                Clock.systemUTC(),
                Duration.ofNanos(1_000)
        );
    }
}