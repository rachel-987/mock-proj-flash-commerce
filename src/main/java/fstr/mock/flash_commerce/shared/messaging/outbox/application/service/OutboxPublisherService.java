package fstr.mock.flash_commerce.shared.messaging.outbox.application.service;

import fstr.mock.flash_commerce.shared.messaging.application.event.PublishReceipt;
import fstr.mock.flash_commerce.shared.messaging.outbox.domain.model.OutboxClaim;
import fstr.mock.flash_commerce.shared.messaging.outbox.application.port.out.OutboxWorkerRepository;
import fstr.mock.flash_commerce.shared.messaging.application.port.out.RawEventPublisher;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Coordinates durable outbox publication.
 * <p>
 * Transaction boundaries:
 * <p>
 * TX3: Claim event.
 * Commit and release database locks.
 * <p>
 * NO TRANSACTION: Send event to Kafka and wait for ACK.
 * <p>
 * TX4: Record success or schedule another attempt.
 * <p>
 * Do not annotate this service with @Transactional.
 */
@Service
@ConditionalOnProperty(name = "app.messaging.kafka.enabled", havingValue = "true")
public class OutboxPublisherService {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisherService.class);

    private final OutboxWorkerRepository workerRepository;

    private final RawEventPublisher rawEventPublisher;

    private final String destination;

    private final Duration leaseDuration;

    private final Duration acknowledgmentTimeout;

    private final int maxAttempts;

    public OutboxPublisherService(

            OutboxWorkerRepository workerRepository,

            RawEventPublisher rawEventPublisher,

            @Value("${app.messaging.kafka.topics.payment-events:" + "flashcommerce.payment.events.v1}") String destination,

            @Value("${app.messaging.outbox.lease-duration:90s}") Duration leaseDuration,

            @Value("${app.messaging.outbox.ack-timeout:40s}") Duration acknowledgmentTimeout,

            @Value("${app.messaging.outbox.max-attempts:5}") int maxAttempts

    ) {

        this.workerRepository = workerRepository;
        this.rawEventPublisher = rawEventPublisher;
        this.destination = destination;
        this.leaseDuration = leaseDuration;
        this.acknowledgmentTimeout = acknowledgmentTimeout;
        this.maxAttempts = maxAttempts;

        // The lease should exceed the expected total
        // publication duration, including producer blocking.
        //
        // This reduces premature reclaim but cannot prevent
        // expiration during long GC pauses or process stalls.
        if (acknowledgmentTimeout.isZero() || acknowledgmentTimeout.isNegative() || leaseDuration.compareTo(acknowledgmentTimeout) <= 0 || maxAttempts < 1) {

            throw new IllegalArgumentException("Invalid outbox publisher configuration");
        }
    }

    /**
     * Publish at most one event.
     * <p>
     * Returns false when no eligible event is available.
     * <p>
     * Returning true means an event was claimed and an
     * attempt was made, not necessarily that it was published.
     */
    public boolean publishNext() {

        requireNoActiveTransaction();

        // TX3: Atomically claim an eligible event.
        var optionalClaim = workerRepository.claimNext(destination, leaseDuration, maxAttempts);

        if (optionalClaim.isEmpty()) {

            return false;
        }

        OutboxClaim claim = optionalClaim.get();

        // The claim transaction must already be committed.
        requireNoActiveTransaction();

        PublishReceipt receipt;

        try {

            // Send the exact JSON snapshot recorded by
            // the original business transaction.
            //
            // Wait for broker acknowledgment outside any
            // database transaction.
            receipt = rawEventPublisher.publish(claim.destination(), claim.messageKey(), claim.payload()).toCompletableFuture().get(acknowledgmentTimeout.toMillis(), TimeUnit.MILLISECONDS);

        } catch (InterruptedException ex) {

            // Preserve interruption during application shutdown.
            //
            // The publication result may be unknown.
            // Leave the event in PROCESSING so that another
            // worker can reclaim it after the lease expires.
            Thread.currentThread().interrupt();

            log.warn("Outbox publication interrupted: eventId={}", claim.eventId());

            return true;

        } catch (TimeoutException ex) {

            // A timeout does NOT prove that Kafka rejected
            // the message. The producer may still complete
            // the send after this local wait has expired.
            //
            // Keep the event claimed until lease expiration
            // instead of immediately launching another send.
            log.warn("Outbox publication outcome unknown: eventId={}, attempt={}", claim.eventId(), claim.attemptCount());

            return true;

        } catch (ExecutionException ex) {

            Throwable cause = ex.getCause();

            String errorCode = cause == null ? "KAFKA_EXECUTION_ERROR" : cause.getClass().getSimpleName();

            recordFailure(claim, errorCode);

            return true;

        } catch (RuntimeException ex) {

            recordFailure(claim, ex.getClass().getSimpleName());

            return true;
        }

        // TX4: Only record PUBLISHED after receiving a
        // successful Kafka publication result.
        //
        // Keep this update outside the network exception
        // handler. If this database operation fails,
        // do not misclassify it as a Kafka send failure.
        //
        // The persisted lease allows recovery later.
        boolean updated = workerRepository.markPublished(claim.eventId(), claim.lockToken());

        if (updated) {

            log.info("""
                    Outbox event published: eventId={}, topic={}, \
                    partition={}, offset={}, attempt={}
                    """, claim.eventId(), receipt.destination(), receipt.partition(), receipt.offset(), claim.attemptCount());

        } else {

            // Kafka may have accepted this message, but
            // this worker no longer owns the outbox event.
            log.warn("Stale outbox worker: eventId={}, lockToken={}", claim.eventId(), claim.lockToken());
        }

        return true;
    }

    /**
     * Process a bounded number of events during one
     * scheduling cycle.
     * <p>
     * Events are claimed individually immediately before
     * publishing, instead of acquiring leases for the
     * entire batch at once.
     */
    public int publishBatch(int batchSize) {

        requireNoActiveTransaction();

        if (batchSize < 1) {

            throw new IllegalArgumentException("batchSize must be positive");
        }

        int attempted = 0;

        while (attempted < batchSize && !Thread.currentThread().isInterrupted()) {

            if (!publishNext()) {

                break;
            }

            attempted++;
        }

        return attempted;
    }

    private void recordFailure(OutboxClaim claim, String errorCode) {

        Duration retryDelay = calculateRetryDelay(claim.attemptCount());

        boolean updated = workerRepository.markPublicationFailed(claim.eventId(), claim.lockToken(), errorCode, retryDelay, maxAttempts);

        if (!updated) {

            log.warn("Ignoring stale outbox failure: eventId={}", claim.eventId());

            return;
        }

        log.warn("""
                        Outbox publication failed: eventId={}, \
                        attempt={}, terminal={}, error={}
                        """,

                claim.eventId(), claim.attemptCount(), claim.attemptCount() >= maxAttempts, errorCode);
    }

    /**
     * Exponential backoff capped at sixty seconds.
     * <p>
     * The first failed attempt waits one second.
     */
    private Duration calculateRetryDelay(int attemptCount) {

        int exponent = Math.min(Math.max(attemptCount - 1, 0), 6);

        long seconds = Math.min(60L, 1L << exponent);

        return Duration.ofSeconds(seconds);
    }

    /**
     * A database transaction must not remain active while
     * waiting for Kafka network operations.
     */
    private void requireNoActiveTransaction() {

        if (TransactionSynchronizationManager.isActualTransactionActive()) {

            throw new IllegalStateException("Outbox publisher must run outside a database transaction");
        }
    }
}
