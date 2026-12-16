package fstr.mock.flash_commerce.shared.messaging.outbox.infrastructure.persistence;

import fstr.mock.flash_commerce.shared.messaging.outbox.domain.model.OutboxClaim;
import fstr.mock.flash_commerce.shared.messaging.outbox.application.port.out.OutboxWorkerRepository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * PostgreSQL implementation of outbox worker operations.
 * <p>
 * Native SQL is used because worker claiming requires
 * database-specific locking and atomic conditional updates.
 * <p>
 * Every operation owns a short database transaction.
 * No Kafka network operation is performed here.
 */
@Repository
public class OutboxWorkerPersistenceAdapter implements OutboxWorkerRepository {

    private final JdbcTemplate jdbcTemplate;

    public OutboxWorkerPersistenceAdapter(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<OutboxClaim> claimNext(String destination, Duration leaseDuration, int maxAttempts) {

        Objects.requireNonNull(destination, "destination");
        Objects.requireNonNull(leaseDuration, "leaseDuration");

        if (leaseDuration.isNegative() || leaseDuration.isZero() || leaseDuration.toMillis() < 1 || maxAttempts < 1) {

            throw new IllegalArgumentException("Invalid outbox claim configuration");
        }

        // Recover expired claims that have exhausted their
        // attempt budget. Otherwise, these events could remain
        // stuck in PROCESSING forever.
        //
        // Use SKIP LOCKED so competing workers do not wait
        // for rows currently being updated.
        jdbcTemplate.update("""
                WITH exhausted AS (
                    SELECT id
                    FROM outbox_events
                    WHERE destination = ?
                      AND status = 'PROCESSING'
                      AND locked_until <= CURRENT_TIMESTAMP
                      AND attempt_count >= ?
                    ORDER BY locked_until, id
                    LIMIT 100
                    FOR UPDATE SKIP LOCKED
                )
                UPDATE outbox_events o
                SET status = 'FAILED',
                    lock_token = NULL,
                    locked_until = NULL,
                    last_error = 'Worker lease expired; retry budget exhausted',
                    updated_at = GREATEST(
                        o.updated_at,
                        CURRENT_TIMESTAMP
                    ),
                    version = o.version + 1
                FROM exhausted e
                WHERE o.id = e.id
                """, destination, maxAttempts);

        UUID lockToken = UUID.randomUUID();

        // Select and claim exactly one eligible event.
        //
        // Using one event per claim avoids claiming an entire
        // batch whose leases might expire while the worker
        // is still publishing earlier events.
        //
        // Database time is used instead of application time
        // to reduce clock-skew problems across instances.
        var claims = jdbcTemplate.query("""
                        WITH candidate AS (
                            SELECT id
                            FROM outbox_events
                            WHERE destination = ?
                              AND attempt_count < ?
                              AND (
                                  (
                                      status = 'PENDING'
                                      AND next_attempt_at <= CURRENT_TIMESTAMP
                                  )
                                  OR
                                  (
                                      status = 'PROCESSING'
                                      AND locked_until <= CURRENT_TIMESTAMP
                                  )
                              )
                            ORDER BY created_at, id
                            LIMIT 1
                            FOR UPDATE SKIP LOCKED
                        )
                        UPDATE outbox_events o
                        SET status = 'PROCESSING',
                            attempt_count = o.attempt_count + 1,
                            lock_token = ?,
                            locked_until =
                                GREATEST(
                                    o.updated_at,
                                    CURRENT_TIMESTAMP
                                )
                                + (? * INTERVAL '1 millisecond'),
                            updated_at = GREATEST(
                                o.updated_at,
                                CURRENT_TIMESTAMP
                            ),
                            version = o.version + 1
                        FROM candidate c
                        WHERE o.id = c.id
                        RETURNING
                            o.id,
                            o.destination,
                            o.message_key,
                            o.payload,
                            o.attempt_count,
                            o.lock_token,
                            o.locked_until
                        """,

                (rs, rowNum) -> new OutboxClaim(

                        rs.getObject("id", UUID.class),

                        rs.getString("destination"),

                        rs.getString("message_key"),

                        rs.getString("payload"),

                        rs.getInt("attempt_count"),

                        rs.getObject("lock_token", UUID.class),

                        rs.getObject("locked_until", OffsetDateTime.class).toInstant()),

                destination, maxAttempts, lockToken, leaseDuration.toMillis());

        // The transaction commits when the Spring proxy
        // returns to the caller.
        //
        // At that point, PostgreSQL row locks are released.
        // The persisted lease and token represent ownership.
        return claims.stream().findFirst();
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean markPublished(UUID eventId, UUID lockToken) {

        // Compare-and-set update:
        //
        // Only the current worker may complete the event.
        // A stale worker must not overwrite a newer claim.
        int updated = jdbcTemplate.update("""
                        UPDATE outbox_events
                        SET status = 'PUBLISHED',
                            published_at = GREATEST(
                                updated_at,
                                CURRENT_TIMESTAMP
                            ),
                            updated_at = GREATEST(
                                updated_at,
                                CURRENT_TIMESTAMP
                            ),
                            locked_until = NULL,
                            lock_token = NULL,
                            last_error = NULL,
                            version = version + 1
                        WHERE id = ?
                          AND status = 'PROCESSING'
                          AND lock_token = ?
                        """,

                eventId, lockToken);

        return updated == 1;
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean markPublicationFailed(UUID eventId, UUID lockToken, String error, Duration retryDelay, int maxAttempts) {

        Objects.requireNonNull(retryDelay, "retryDelay");

        if (retryDelay.isNegative() || maxAttempts < 1) {

            throw new IllegalArgumentException("Invalid outbox retry configuration");
        }

        String sanitizedError = sanitizeError(error);

        // attempt_count was incremented during claim.
        //
        // Do not increment it again here, otherwise one
        // publication attempt would be counted twice.
        //
        // A failed event remains persisted for investigation
        // and future controlled replay.
        int updated = jdbcTemplate.update("""
                        UPDATE outbox_events
                        SET status = CASE
                                WHEN attempt_count >= ?
                                    THEN 'FAILED'
                                ELSE 'PENDING'
                            END,
                            next_attempt_at = GREATEST(
                                updated_at,
                                CURRENT_TIMESTAMP
                            )
                            + (? * INTERVAL '1 millisecond'),
                            updated_at = GREATEST(
                                updated_at,
                                CURRENT_TIMESTAMP
                            ),
                            locked_until = NULL,
                            lock_token = NULL,
                            last_error = ?,
                            version = version + 1
                        WHERE id = ?
                          AND status = 'PROCESSING'
                          AND lock_token = ?
                        """,

                maxAttempts, retryDelay.toMillis(), sanitizedError, eventId, lockToken);

        return updated == 1;
    }

    /**
     * Prevent failure metadata from exceeding the database
     * column length or containing unnecessary line breaks.
     * <p>
     * The caller should provide a non-sensitive error code
     * instead of a raw network response or credential.
     */
    private String sanitizeError(String error) {

        if (error == null || error.isBlank()) {

            return "UNKNOWN_PUBLICATION_ERROR";
        }

        String sanitized = error.replace('\r', ' ').replace('\n', ' ');

        return sanitized.substring(0, Math.min(sanitized.length(), 1000));
    }
}
