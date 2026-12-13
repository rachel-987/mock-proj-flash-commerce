package fstr.mock.flash_commerce.order.model;

import fstr.mock.flash_commerce.shared.exception.BusinessException;
import fstr.mock.flash_commerce.shared.exception.ErrorCode;
import fstr.mock.flash_commerce.shared.model.Money;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class OrderTest {

    private static final Instant NOW =
            Instant.parse("2026-12-20T05:00:00Z");

    private static final Duration TIMEOUT =
            Duration.ofMinutes(15);

    private static final Instant EXPIRES_AT =
            NOW.plus(TIMEOUT);

    private static final Money PRICE =
            Money.of(new BigDecimal("12000000"));

    private Order order;

    @BeforeEach
    void setUp() {
        order = createOrder(2, PRICE);
    }

    @Test
    void shouldCreateOrder() {

        assertNotNull(order.getId());

        assertEquals(
                Order.Status.PENDING_PAYMENT,
                order.getStatus()
        );

        assertEquals(2, order.getQuantity());

        assertEquals(EXPIRES_AT, order.getExpiresAt());

        assertNull(order.getPaidAt());
    }

    @Test
    void shouldCalculateTotalAmount() {

        assertEquals(
                new BigDecimal("24000000"),
                order.getTotalAmount().amount()
        );
    }

    @Test
    void shouldRejectZeroQuantity() {

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> createOrder(0, PRICE)
        );

        assertEquals(
                ErrorCode.INVALID_ORDER_QUANTITY,
                ex.getErrorCode()
        );
    }

    @Test
    void shouldRejectNegativeQuantity() {

        assertThrows(
                BusinessException.class,
                () -> createOrder(-1, PRICE)
        );
    }

    @Test
    void shouldRejectZeroPrice() {

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> createOrder(
                        1,
                        Money.of(BigDecimal.ZERO)
                )
        );

        assertEquals(
                ErrorCode.INVALID_ORDER_PRICE,
                ex.getErrorCode()
        );
    }

    @Test
    void shouldMarkOrderPaid() {

        Instant paidAt = NOW.plusSeconds(60);

        order.markPaid(paidAt);

        assertEquals(
                Order.Status.PAID,
                order.getStatus()
        );

        assertEquals(paidAt, order.getPaidAt());
    }

    @Test
    void shouldRejectPaymentAfterExpiration() {

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> order.markPaid(
                        EXPIRES_AT.plusSeconds(1)
                )
        );

        assertEquals(
                ErrorCode.ORDER_EXPIRED,
                ex.getErrorCode()
        );

        assertEquals(
                Order.Status.PENDING_PAYMENT,
                order.getStatus()
        );
    }

    @Test
    void shouldRejectPaymentAtExpirationTime() {

        assertThrows(
                BusinessException.class,
                () -> order.markPaid(EXPIRES_AT)
        );
    }

    @Test
    void shouldRejectPayingTwice() {

        order.markPaid(NOW.plusSeconds(60));

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> order.markPaid(
                        NOW.plusSeconds(120)
                )
        );

        assertEquals(
                ErrorCode.INVALID_ORDER_STATE,
                ex.getErrorCode()
        );
    }

    @Test
    void shouldCancelOrder() {

        order.cancel(NOW.plusSeconds(60));

        assertEquals(
                Order.Status.CANCELLED,
                order.getStatus()
        );

        assertNull(order.getPaidAt());
    }

    @Test
    void shouldRejectCancellingPaidOrder() {

        order.markPaid(NOW.plusSeconds(60));

        assertThrows(
                BusinessException.class,
                () -> order.cancel(
                        NOW.plusSeconds(120)
                )
        );
    }

    @Test
    void shouldRejectPayingCancelledOrder() {

        order.cancel(NOW.plusSeconds(60));

        assertThrows(
                BusinessException.class,
                () -> order.markPaid(
                        NOW.plusSeconds(120)
                )
        );
    }

    @Test
    void shouldExpireOrder() {

        order.expire(EXPIRES_AT);

        assertEquals(
                Order.Status.EXPIRED,
                order.getStatus()
        );

        assertTrue(order.isExpired(EXPIRES_AT));
    }

    @Test
    void shouldRejectExpirationBeforeDeadline() {

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> order.expire(
                        EXPIRES_AT.minusSeconds(1)
                )
        );

        assertEquals(
                ErrorCode.INVALID_ORDER_TIME,
                ex.getErrorCode()
        );
    }

    @Test
    void shouldAllowPaymentBeforeExpiration() {

        assertTrue(
                order.canPay(
                        EXPIRES_AT.minusSeconds(1)
                )
        );
    }

    @Test
    void shouldNotAllowPaymentAtExpiration() {

        assertFalse(order.canPay(EXPIRES_AT));
    }

    @Test
    void shouldNotAllowPaymentAfterPaid() {

        order.markPaid(NOW.plusSeconds(60));

        assertFalse(
                order.canPay(NOW.plusSeconds(120))
        );
    }

    @Test
    void shouldRejectEmptyIdempotencyKey() {

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> Order.create(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "",
                        1,
                        PRICE,
                        TIMEOUT,
                        NOW
                )
        );

        assertEquals(
                ErrorCode.INVALID_ORDER_IDEMPOTENCY_KEY,
                ex.getErrorCode()
        );
    }

    @Test
    void shouldRejectInvalidPaymentTimeout() {

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> Order.create(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "order-request-001",
                        1,
                        PRICE,
                        Duration.ZERO,
                        NOW
                )
        );

        assertEquals(
                ErrorCode.INVALID_ORDER_TIME,
                ex.getErrorCode()
        );
    }

    private Order createOrder(
            long quantity,
            Money price
    ) {
        return Order.create(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                "order-request-001",
                quantity,
                price,
                TIMEOUT,
                NOW
        );
    }
}