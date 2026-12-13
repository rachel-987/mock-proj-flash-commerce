package fstr.mock.flash_commerce.flashsale.model;

import fstr.mock.flash_commerce.shared.exception.BusinessException;
import fstr.mock.flash_commerce.shared.exception.ErrorCode;
import fstr.mock.flash_commerce.shared.model.Money;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class FlashSaleTest {

    private static final Instant NOW =
            Instant.parse("2026-12-20T04:00:00Z");

    private static final Instant START =
            NOW.plusSeconds(3600);

    private static final Instant END =
            START.plusSeconds(3600);

    private static final Money ORIGINAL_PRICE =
            Money.of(new BigDecimal("18000000"));

    private static final Money SALE_PRICE =
            Money.of(new BigDecimal("12000000"));

    private FlashSale flashSale;

    @BeforeEach
    void setUp() {

        flashSale = FlashSale.create(
                UUID.randomUUID(),
                "Samsung Flash Sale",
                ORIGINAL_PRICE,
                SALE_PRICE,
                50,
                10,
                START,
                END,
                NOW
        );
    }

    @Test
    void shouldCreateFlashSale() {

        assertNotNull(flashSale.getId());

        assertEquals(
                FlashSale.Status.DRAFT,
                flashSale.getStatus()
        );

        assertEquals(50, flashSale.getTotalQuantity());
        assertEquals(0, flashSale.getReservedQuantity());
        assertEquals(0, flashSale.getSoldQuantity());
        assertEquals(50, flashSale.getAvailableQuantity());
    }

    @Test
    void shouldRejectInvalidSalePrice() {

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> FlashSale.create(
                        UUID.randomUUID(),
                        "Invalid Price",
                        ORIGINAL_PRICE,
                        ORIGINAL_PRICE,
                        50,
                        10,
                        START,
                        END,
                        NOW
                )
        );

        assertEquals(
                ErrorCode.INVALID_FLASH_SALE_PRICE,
                ex.getErrorCode()
        );
    }

    @Test
    void shouldRejectInvalidTimeRange() {

        assertThrows(
                BusinessException.class,
                () -> FlashSale.create(
                        UUID.randomUUID(),
                        "Invalid Time",
                        ORIGINAL_PRICE,
                        SALE_PRICE,
                        50,
                        10,
                        START,
                        START,
                        NOW
                )
        );
    }

    @Test
    void shouldPublishFlashSale() {

        flashSale.publish(NOW);

        assertEquals(
                FlashSale.Status.PUBLISHED,
                flashSale.getStatus()
        );
    }

    @Test
    void shouldRejectPublishingTwice() {

        flashSale.publish(NOW);

        assertThrows(
                BusinessException.class,
                () -> flashSale.publish(NOW)
        );
    }

    @Test
    void shouldNotBeActiveWhenDraft() {

        assertFalse(flashSale.isActive(START));
    }

    @Test
    void shouldNotBeActiveBeforeStartTime() {

        flashSale.publish(NOW);

        assertFalse(
                flashSale.isActive(START.minusSeconds(1))
        );
    }

    @Test
    void shouldBeActiveAtStartTime() {

        flashSale.publish(NOW);

        assertTrue(flashSale.isActive(START));
    }

    @Test
    void shouldNotBeActiveAtEndTime() {

        flashSale.publish(NOW);

        assertFalse(flashSale.isActive(END));
    }

    @Test
    void shouldReserveQuantity() {

        flashSale.publish(NOW);

        flashSale.reserve(5, START);

        assertEquals(5, flashSale.getReservedQuantity());
        assertEquals(0, flashSale.getSoldQuantity());
        assertEquals(45, flashSale.getAvailableQuantity());
    }

    @Test
    void shouldRejectReserveBeforeStartTime() {

        flashSale.publish(NOW);

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> flashSale.reserve(1, NOW)
        );

        assertEquals(
                ErrorCode.FLASH_SALE_NOT_ACTIVE,
                ex.getErrorCode()
        );
    }

    @Test
    void shouldRejectReserveAboveCustomerLimit() {

        flashSale.publish(NOW);

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> flashSale.reserve(11, START)
        );

        assertEquals(
                ErrorCode.FLASH_SALE_LIMIT_EXCEEDED,
                ex.getErrorCode()
        );
    }

    @Test
    void shouldRejectWhenSaleQuantityExhausted() {

        flashSale.publish(NOW);

        for (int i = 0; i < 5; i++) {
            flashSale.reserve(10, START);
        }

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> flashSale.reserve(1, START)
        );

        assertEquals(
                ErrorCode.FLASH_SALE_INSUFFICIENT_QUANTITY,
                ex.getErrorCode()
        );
    }

    @Test
    void shouldReleaseQuantity() {

        flashSale.publish(NOW);

        flashSale.reserve(10, START);

        flashSale.release(4, START.plusSeconds(1));

        assertEquals(6, flashSale.getReservedQuantity());
        assertEquals(44, flashSale.getAvailableQuantity());
    }

    @Test
    void shouldConfirmQuantity() {

        flashSale.publish(NOW);

        flashSale.reserve(10, START);

        flashSale.confirm(6, START.plusSeconds(1));

        assertEquals(4, flashSale.getReservedQuantity());
        assertEquals(6, flashSale.getSoldQuantity());
        assertEquals(40, flashSale.getAvailableQuantity());
    }

    @Test
    void shouldConfirmAfterFlashSaleEnded() {

        flashSale.publish(NOW);

        flashSale.reserve(5, START);

        flashSale.end(END);

        flashSale.confirm(5, END.plusSeconds(60));

        assertEquals(
                FlashSale.Status.ENDED,
                flashSale.getStatus()
        );

        assertEquals(5, flashSale.getSoldQuantity());
        assertEquals(0, flashSale.getReservedQuantity());
    }

    @Test
    void shouldRejectConfirmWithoutReservation() {

        flashSale.publish(NOW);

        assertThrows(
                BusinessException.class,
                () -> flashSale.confirm(1, START)
        );
    }

    @Test
    void shouldCancelFlashSale() {

        flashSale.cancel(NOW);

        assertEquals(
                FlashSale.Status.CANCELLED,
                flashSale.getStatus()
        );

        assertFalse(flashSale.isActive(START));
    }

    @Test
    void shouldRejectPublishingCancelledFlashSale() {

        flashSale.cancel(NOW);

        assertThrows(
                BusinessException.class,
                () -> flashSale.publish(NOW)
        );
    }

    @Test
    void shouldEndFlashSale() {

        flashSale.publish(NOW);

        flashSale.end(END);

        assertEquals(
                FlashSale.Status.ENDED,
                flashSale.getStatus()
        );
    }

    @Test
    void shouldRejectEndingBeforeEndTime() {

        flashSale.publish(NOW);

        assertThrows(
                BusinessException.class,
                () -> flashSale.end(START)
        );
    }
}