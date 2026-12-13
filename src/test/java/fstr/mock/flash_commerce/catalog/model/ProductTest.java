package fstr.mock.flash_commerce.catalog.model;

import fstr.mock.flash_commerce.shared.exception.BusinessException;
import fstr.mock.flash_commerce.shared.exception.ErrorCode;
import fstr.mock.flash_commerce.shared.model.Money;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class ProductTest {

    private static final Instant NOW =
            Instant.parse("2026-01-01T00:00:00Z");

    private Product product;

    @BeforeEach
    void setUp() {

        product = Product.create(
                Sku.of("IP001"),
                "iPhone 16",
                "128GB Black",
                Money.of(new BigDecimal("20000000")),
                NOW
        );
    }

    @Test
    void shouldCreateProductSuccessfully() {

        assertNotNull(product.getId());

        assertEquals(
                Sku.of("IP001"),
                product.getSku()
        );

        assertEquals(
                "iPhone 16",
                product.getName()
        );

        assertEquals(
                Product.Status.ACTIVE,
                product.getStatus()
        );

        assertEquals(NOW, product.getCreatedAt());
        assertEquals(NOW, product.getUpdatedAt());
    }

    @Test
    void shouldRejectBlankName() {

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> Product.create(
                        Sku.of("IP002"),
                        "",
                        "Description",
                        Money.of(BigDecimal.TEN),
                        NOW
                )
        );

        assertEquals(
                ErrorCode.INVALID_PRODUCT_NAME,
                exception.getErrorCode()
        );
    }

    @Test
    void shouldRejectZeroPrice() {

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> Product.create(
                        Sku.of("IP002"),
                        "iPhone",
                        "",
                        Money.of(BigDecimal.ZERO),
                        NOW
                )
        );

        assertEquals(
                ErrorCode.INVALID_PRODUCT_PRICE,
                exception.getErrorCode()
        );
    }

    @Test
    void shouldUpdateProduct() {

        Instant updatedTime = NOW.plusSeconds(60);

        product.update(
                "iPhone 16 Pro",
                "New description",
                Money.of(new BigDecimal("25000000")),
                updatedTime
        );

        assertEquals(
                "iPhone 16 Pro",
                product.getName()
        );

        assertEquals(
                "New description",
                product.getDescription()
        );

        assertEquals(
                new BigDecimal("25000000"),
                product.getPrice().amount()
        );

        assertEquals(NOW, product.getCreatedAt());
        assertEquals(updatedTime, product.getUpdatedAt());
    }

    @Test
    void shouldDeactivateProduct() {

        Instant updatedTime = NOW.plusSeconds(60);

        product.deactivate(updatedTime);

        assertFalse(product.isActive());

        assertEquals(
                Product.Status.INACTIVE,
                product.getStatus()
        );

        assertEquals(
                updatedTime,
                product.getUpdatedAt()
        );
    }

    @Test
    void shouldActivateProduct() {

        product.deactivate(NOW.plusSeconds(60));

        product.activate(NOW.plusSeconds(120));

        assertTrue(product.isActive());

        assertEquals(
                Product.Status.ACTIVE,
                product.getStatus()
        );
    }

    @Test
    void shouldNotChangeTimestampWhenAlreadyInactive() {

        Instant firstUpdate = NOW.plusSeconds(60);

        product.deactivate(firstUpdate);

        product.deactivate(NOW.plusSeconds(120));

        assertEquals(
                firstUpdate,
                product.getUpdatedAt()
        );
    }

    @Test
    void shouldPreserveStateWhenUpdateFails() {

        assertThrows(
                BusinessException.class,
                () -> product.update(
                        "New name",
                        "A".repeat(2001),
                        Money.of(BigDecimal.TEN),
                        NOW.plusSeconds(60)
                )
        );

        assertEquals(
                "iPhone 16",
                product.getName()
        );

        assertEquals(NOW, product.getUpdatedAt());
    }

    @Test
    void shouldRestoreExistingProduct() {

        product.deactivate(NOW.plusSeconds(60));

        Product restored = Product.restore(
                product.getId(),
                product.getSku(),
                product.getName(),
                product.getDescription(),
                product.getPrice(),
                product.getStatus(),
                product.getCreatedAt(),
                product.getUpdatedAt()
        );

        assertEquals(
                product.getId(),
                restored.getId()
        );

        assertEquals(
                Product.Status.INACTIVE,
                restored.getStatus()
        );

        assertEquals(
                product.getCreatedAt(),
                restored.getCreatedAt()
        );

        assertEquals(
                product.getUpdatedAt(),
                restored.getUpdatedAt()
        );
    }
}
