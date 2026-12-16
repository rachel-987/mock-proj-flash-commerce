package fstr.mock.flash_commerce.shared.messaging.outbox;

import fstr.mock.flash_commerce.shared.messaging.outbox.domain.model.OutboxEvent;
import fstr.mock.flash_commerce.shared.messaging.outbox.domain.model.OutboxStatus;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class OutboxEventTest {

    private static final Instant NOW =
            Instant.parse("2026-12-13T10:00:00Z");

    private static final UUID EVENT_ID =
            UUID.randomUUID();

    private static final String PAYLOAD = """
            {"eventType":"PaymentSucceeded"}
            """;

    private OutboxEvent createEvent() {

        return OutboxEvent.create(
                EVENT_ID,
                "Payment",
                "ORD-001",
                "PaymentSucceeded",
                1,
                "flashcommerce.payment.events.v1",
                "ORD-001",
                PAYLOAD,
                NOW
        );
    }

    @Test
    void shouldCreatePendingEvent() {

        var event = createEvent();

        assertAll(
                () -> assertEquals(
                        EVENT_ID, event.getId()
                ),
                () -> assertEquals(
                        OutboxStatus.PENDING,
                        event.getStatus()
                ),
                () -> assertEquals(
                        0, event.getAttemptCount()
                ),
                () -> assertEquals(
                        NOW, event.getNextAttemptAt()
                ),
                () -> assertNull(event.getPublishedAt()),
                () -> assertNull(event.getLockToken()),
                () -> assertNull(event.getLockedUntil()),
                () -> assertNull(event.getVersion())
        );
    }

    @Test
    void shouldPreserveOriginalPayload() {

        var event = createEvent();

        // The publisher must reuse this snapshot.
        assertEquals(
                PAYLOAD,
                event.getPayload()
        );
    }

    @Test
    void shouldBeReadyAtScheduledTime() {

        var event = createEvent();

        assertFalse(
                event.isReadyToPublish(
                        NOW.minusSeconds(1)
                )
        );

        assertTrue(
                event.isReadyToPublish(NOW)
        );

        assertTrue(
                event.isReadyToPublish(
                        NOW.plusSeconds(1)
                )
        );
    }

    @Test
    void shouldRejectBlankDestination() {

        assertThrows(
                IllegalArgumentException.class,
                () -> OutboxEvent.create(
                        EVENT_ID,
                        "Payment",
                        "ORD-001",
                        "PaymentSucceeded",
                        1,
                        "",
                        "ORD-001",
                        PAYLOAD,
                        NOW
                )
        );
    }

    @Test
    void shouldRejectBlankPayload() {

        assertThrows(
                IllegalArgumentException.class,
                () -> OutboxEvent.create(
                        EVENT_ID,
                        "Payment",
                        "ORD-001",
                        "PaymentSucceeded",
                        1,
                        "payment.events",
                        "ORD-001",
                        " ",
                        NOW
                )
        );
    }

    @Test
    void shouldRejectInvalidEventVersion() {

        assertThrows(
                IllegalArgumentException.class,
                () -> OutboxEvent.create(
                        EVENT_ID,
                        "Payment",
                        "ORD-001",
                        "PaymentSucceeded",
                        0,
                        "payment.events",
                        "ORD-001",
                        PAYLOAD,
                        NOW
                )
        );
    }

    @Test
    void shouldRejectProcessingEventWithoutLease() {

        // A processing event must identify its current owner.
        assertThrows(
                IllegalArgumentException.class,
                () -> OutboxEvent.rehydrate(
                        EVENT_ID,
                        "Payment",
                        "ORD-001",
                        "PaymentSucceeded",
                        1,
                        "payment.events",
                        "ORD-001",
                        PAYLOAD,
                        OutboxStatus.PROCESSING,
                        1,
                        NOW,
                        NOW,
                        NOW,
                        null,
                        null,
                        null,
                        null,
                        1L
                )
        );
    }

    @Test
    void shouldRejectPublishedEventWithoutTimestamp() {

        assertThrows(
                IllegalArgumentException.class,
                () -> OutboxEvent.rehydrate(
                        EVENT_ID,
                        "Payment",
                        "ORD-001",
                        "PaymentSucceeded",
                        1,
                        "payment.events",
                        "ORD-001",
                        PAYLOAD,
                        OutboxStatus.PUBLISHED,
                        1,
                        NOW,
                        NOW,
                        NOW,
                        null,
                        null,
                        null,
                        null,
                        1L
                )
        );
    }

    @Test
    void shouldRejectFailedEventWithoutReason() {

        assertThrows(
                IllegalArgumentException.class,
                () -> OutboxEvent.rehydrate(
                        EVENT_ID,
                        "Payment",
                        "ORD-001",
                        "PaymentSucceeded",
                        1,
                        "payment.events",
                        "ORD-001",
                        PAYLOAD,
                        OutboxStatus.FAILED,
                        3,
                        NOW,
                        NOW,
                        NOW,
                        null,
                        null,
                        null,
                        null,
                        3L
                )
        );
    }

    @Test
    void shouldNotPublishAlreadyPublishedEvent() {

        var event = OutboxEvent.rehydrate(
                EVENT_ID,
                "Payment",
                "ORD-001",
                "PaymentSucceeded",
                1,
                "payment.events",
                "ORD-001",
                PAYLOAD,
                OutboxStatus.PUBLISHED,
                1,
                NOW,
                NOW,
                NOW.plusSeconds(1),
                NOW.plusSeconds(1),
                null,
                null,
                null,
                1L
        );

        assertFalse(
                event.isReadyToPublish(
                        NOW.plusSeconds(10)
                )
        );
    }
}