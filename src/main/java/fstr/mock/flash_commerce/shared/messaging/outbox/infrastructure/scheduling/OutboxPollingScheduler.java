package fstr.mock.flash_commerce.shared.messaging.outbox.infrastructure.scheduling;

import fstr.mock.flash_commerce.shared.messaging.outbox.application.service.OutboxPublisherService;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Scheduled entry point for outbox publication.
 * <p>
 * The scheduler contains no business logic and does
 * not own a database transaction.
 */
@Component
@ConditionalOnProperty(name = {"app.messaging.kafka.enabled", "app.messaging.outbox.enabled", "app.scheduling.enabled"}, havingValue = "true")
public class OutboxPollingScheduler {

    private static final Logger log = LoggerFactory.getLogger(OutboxPollingScheduler.class);

    private final OutboxPublisherService publisherService;

    private final int batchSize;

    public OutboxPollingScheduler(

            OutboxPublisherService publisherService,

            @Value("${app.messaging.outbox.batch-size:10}") int batchSize

    ) {

        this.publisherService = publisherService;
        this.batchSize = batchSize;
    }

    /**
     * Fixed delay prevents the next scheduling cycle
     * from starting before the current cycle completes
     * on this scheduled task.
     * <p>
     * Multiple application instances can still execute
     * concurrently. Database claiming coordinates them.
     */
    @Scheduled(fixedDelayString = "${app.messaging.outbox.poll-interval-ms:1000}")
    public void publishPendingEvents() {

        try {

            int attempted = publisherService.publishBatch(batchSize);

            if (attempted > 0) {

                log.info("Outbox polling completed: attempted={}", attempted);
            }

        } catch (RuntimeException ex) {

            // A failed polling cycle must not permanently
            // stop future scheduled executions.
            //
            // Any already claimed event remains recoverable
            // through its persisted lease.
            log.error("Outbox polling cycle failed", ex);
        }
    }
}
