package fstr.mock.flash_commerce.payment.infrastructure.persistence;

import fstr.mock.flash_commerce.payment.domain.model.Payment;
import fstr.mock.flash_commerce.payment.domain.model.PaymentStatus;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for domain/persistence mapping.
 * <p>
 * No Spring or PostgreSQL required.
 */
class PaymentPersistenceMapperTest {

    private static final Instant NOW = Instant.parse("2026-12-20T04:00:00Z");

    private static final BigDecimal AMOUNT = new BigDecimal("12000000");

    /**
     * TC01 - New domain aggregate must retain
     * its identity and null version.
     */
    @Test
    void shouldMapNewPaymentToJpaEntity() {

        Payment payment = Payment.create(UUID.randomUUID(), AMOUNT, "payment:" + UUID.randomUUID(), NOW);

        PaymentJpaEntity entity = PaymentPersistenceMapper.toEntity(payment);

        assertAll(() -> assertEquals(payment.getId(), entity.getId()),

                () -> assertEquals(payment.getOrderId(), entity.getOrderId()),

                () -> assertEquals(payment.getAmount(), entity.getAmount()),

                () -> assertEquals(PaymentStatus.PENDING, entity.getStatus()),

                () -> assertNull(entity.getVersion()));
    }

    /**
     * TC02 - Rehydration must preserve
     * the persisted optimistic locking version.
     */
    @Test
    void shouldMapJpaEntityToDomain() {

        UUID id = UUID.randomUUID();

        UUID orderId = UUID.randomUUID();

        PaymentJpaEntity entity = new PaymentJpaEntity(id, orderId, AMOUNT, "VND", PaymentStatus.SUCCEEDED, "payment:" + orderId, "GW-TXN-001", null, NOW, NOW.plusSeconds(1), 3L);

        Payment payment = PaymentPersistenceMapper.toDomain(entity);

        assertAll(() -> assertEquals(id, payment.getId()),

                () -> assertEquals(orderId, payment.getOrderId()),

                () -> assertTrue(payment.isSucceeded()),

                () -> assertEquals("GW-TXN-001", payment.getGatewayTransactionId()),

                () -> assertEquals(Long.valueOf(3L), payment.getVersion()));
    }

    /**
     * TC03 - Round-trip mapping must preserve
     * an UNKNOWN payment and reconciliation reason.
     */
    @Test
    void shouldPreserveUnknownPaymentState() {

        Payment original = Payment.create(UUID.randomUUID(), AMOUNT, "payment:" + UUID.randomUUID(), NOW);

        original.startProcessing(NOW.plusSeconds(1));

        original.markUnknown("GATEWAY_TIMEOUT", NOW.plusSeconds(2));

        Payment restored = PaymentPersistenceMapper.toDomain(PaymentPersistenceMapper.toEntity(original));

        assertAll(() -> assertEquals(original.getId(), restored.getId()),

                () -> assertTrue(restored.isUnknown()),

                () -> assertEquals(original.getFailureReason(), restored.getFailureReason()),

                () -> assertEquals(original.getCreatedAt(), restored.getCreatedAt()),

                () -> assertEquals(original.getUpdatedAt(), restored.getUpdatedAt()),

                () -> assertEquals(original.getVersion(), restored.getVersion()));
    }

    /**
     * TC04 - Existing aggregate must preserve
     * its version when mapped back to JPA.
     */
    @Test
    void shouldPreserveExistingPaymentVersion() {

        Payment payment = Payment.rehydrate(
                UUID.randomUUID(),
                UUID.randomUUID(),
                AMOUNT,
                "VND",
                "payment:" + UUID.randomUUID(),
                PaymentStatus.PROCESSING,
                null,
                null,
                NOW,
                NOW.plusSeconds(1), 5L);

        PaymentJpaEntity entity = PaymentPersistenceMapper.toEntity(payment);

        assertEquals(Long.valueOf(5L), entity.getVersion());
    }
}
