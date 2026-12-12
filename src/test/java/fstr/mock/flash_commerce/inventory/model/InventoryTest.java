package fstr.mock.flash_commerce.inventory.model;

import fstr.mock.flash_commerce.shared.exception.BusinessException;
import fstr.mock.flash_commerce.shared.exception.ErrorCode;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class InventoryTest {

    private static final Instant NOW =
            Instant.parse("2026-01-01T00:00:00Z");

    private Inventory inventory;

    @BeforeEach
    void setUp() {
        inventory = Inventory.create(
                UUID.randomUUID(),
                100,
                NOW
        );
    }

    @Test
    void shouldCreateInventory() {

        assertNotNull(inventory.getId());

        assertEquals(100, inventory.getTotalStock());
        assertEquals(0, inventory.getReservedStock());
        assertEquals(100, inventory.getAvailableStock());
    }

    @Test
    void shouldRestockInventory() {

        inventory.restock(50, NOW.plusSeconds(1));

        assertEquals(150, inventory.getTotalStock());
        assertEquals(150, inventory.getAvailableStock());
    }

    @Test
    void shouldReserveStock() {

        inventory.reserve(20, NOW.plusSeconds(1));

        assertEquals(100, inventory.getTotalStock());
        assertEquals(20, inventory.getReservedStock());
        assertEquals(80, inventory.getAvailableStock());
    }

    @Test
    void shouldRejectInsufficientStock() {

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> inventory.reserve(
                        101,
                        NOW.plusSeconds(1)
                )
        );

        assertEquals(
                ErrorCode.INSUFFICIENT_STOCK,
                ex.getErrorCode()
        );

        assertEquals(0, inventory.getReservedStock());
        assertEquals(100, inventory.getAvailableStock());
    }

    @Test
    void shouldReserveAllAvailableStock() {

        inventory.reserve(100, NOW.plusSeconds(1));

        assertEquals(100, inventory.getReservedStock());
        assertEquals(0, inventory.getAvailableStock());
    }

    @Test
    void shouldReleaseStock() {

        inventory.reserve(20, NOW.plusSeconds(1));

        inventory.release(10, NOW.plusSeconds(2));

        assertEquals(100, inventory.getTotalStock());
        assertEquals(10, inventory.getReservedStock());
        assertEquals(90, inventory.getAvailableStock());
    }

    @Test
    void shouldConfirmStock() {

        inventory.reserve(20, NOW.plusSeconds(1));

        inventory.confirm(20, NOW.plusSeconds(2));

        assertEquals(80, inventory.getTotalStock());
        assertEquals(0, inventory.getReservedStock());
        assertEquals(80, inventory.getAvailableStock());
    }

    @Test
    void shouldRejectReleaseMoreThanReservedStock() {

        inventory.reserve(20, NOW.plusSeconds(1));

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> inventory.release(
                        30,
                        NOW.plusSeconds(2)
                )
        );

        assertEquals(
                ErrorCode.INSUFFICIENT_RESERVED_STOCK,
                ex.getErrorCode()
        );

        assertEquals(20, inventory.getReservedStock());
    }

    @Test
    void shouldRejectConfirmMoreThanReservedStock() {

        assertThrows(
                BusinessException.class,
                () -> inventory.confirm(
                        10,
                        NOW.plusSeconds(1)
                )
        );
    }

    @Test
    void shouldRejectNegativeQuantity() {

        assertThrows(
                BusinessException.class,
                () -> inventory.reserve(
                        -10,
                        NOW.plusSeconds(1)
                )
        );
    }

    @Test
    void shouldRejectNegativeInitialStock() {

        assertThrows(
                BusinessException.class,
                () -> Inventory.create(
                        UUID.randomUUID(),
                        -100,
                        NOW
                )
        );
    }

    @Test
    void shouldRejectInvalidRestoredState() {

        assertThrows(
                BusinessException.class,
                () -> Inventory.restore(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        100,
                        120,
                        NOW,
                        NOW,
                        0L
                )
        );
    }

    @Test
    void shouldUpdateTimestamp() {

        Instant updatedTime = NOW.plusSeconds(60);

        inventory.reserve(10, updatedTime);

        assertEquals(NOW, inventory.getCreatedAt());
        assertEquals(updatedTime, inventory.getUpdatedAt());
    }

    @Test
    void shouldRejectStockOverflow() {

        assertThrows(
                BusinessException.class,
                () -> inventory.restock(
                        Long.MAX_VALUE,
                        NOW.plusSeconds(1)
                )
        );

        assertEquals(100, inventory.getTotalStock());
    }

    @Test
    void shouldCreateInventoryWithNullVersion() {

        assertNull(inventory.getVersion());
    }

    @Test
    void shouldRestoreInventoryWithExistingVersion() {

        Inventory restored = Inventory.restore(
                UUID.randomUUID(),
                UUID.randomUUID(),
                100,
                20,
                NOW,
                NOW,
                5L
        );

        assertEquals(5L, restored.getVersion());
    }
}