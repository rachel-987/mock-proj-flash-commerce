
package fstr.mock.flash_commerce.payment.domain.model;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for Payment Aggregate Root.
 *
 * Covered features:
 *
 * 1. Payment creation.
 * 2. Monetary invariants.
 * 3. Successful payment processing.
 * 4. Confirmed payment failures.
 * 5. Unknown payment outcomes.
 * 6. Refund state transitions.
 * 7. Invalid state transitions.
 * 8. Timestamp invariants.
 * 9. Persistence rehydration.
 * 10. State preservation after validation failure.
 *
 * No Spring Context or infrastructure is required.
 */
class PaymentTest {

    private static final Instant NOW =
            Instant.parse("2026-12-20T04:00:00Z");

    private static final Instant PROCESSING_AT =
            NOW.plusSeconds(1);

    private static final Instant COMPLETED_AT =
            NOW.plusSeconds(2);

    private static final Instant REFUNDED_AT =
            NOW.plusSeconds(3);

    private static final BigDecimal AMOUNT =
            new BigDecimal("12000000");

    private static final String TRANSACTION_ID =
            "GW-TXN-001";

    private UUID orderId;

    private String idempotencyKey;

    private Payment payment;

    // ================================================
    // TEST SETUP
    // ================================================

    @BeforeEach
    void setUp() {

        orderId = UUID.randomUUID();

        idempotencyKey =
                "payment:" + orderId;

        payment = Payment.create(
                orderId,
                AMOUNT,
                idempotencyKey,
                NOW
        );
    }

    /**
     * Move the current payment to PROCESSING.
     */
    private void startProcessing() {

        payment.startProcessing(PROCESSING_AT);
    }

    /**
     * Prepare a successfully completed payment.
     */
    private void completePayment() {

        startProcessing();

        payment.succeed(
                TRANSACTION_ID,
                COMPLETED_AT
        );
    }

    // ================================================
    // GROUP 1: PAYMENT CREATION
    // ================================================

    /**
     * TC01 - Create a valid pending payment.
     */
    @Test
    void shouldCreatePendingPayment() {

        assertAll(

                () -> assertNotNull(
                        payment.getId()
                ),

                () -> assertEquals(
                        orderId,
                        payment.getOrderId()
                ),

                () -> assertEquals(
                        AMOUNT,
                        payment.getAmount()
                ),

                () -> assertEquals(
                        "VND",
                        payment.getCurrency()
                ),

                () -> assertEquals(
                        PaymentStatus.PENDING,
                        payment.getStatus()
                ),

                () -> assertEquals(
                        idempotencyKey,
                        payment.getIdempotencyKey()
                ),

                () -> assertEquals(
                        NOW,
                        payment.getCreatedAt()
                ),

                () -> assertEquals(
                        NOW,
                        payment.getUpdatedAt()
                ),

                () -> assertNull(
                        payment.getGatewayTransactionId()
                ),

                () -> assertNull(
                        payment.getFailureReason()
                ),

                () -> assertNull(
                        payment.getVersion()
                )
        );
    }

    /**
     * TC02 - Reject zero payment amount.
     */
    @Test
    void shouldRejectZeroAmount() {

        assertThrows(
                IllegalArgumentException.class,
                () -> Payment.create(
                        orderId,
                        BigDecimal.ZERO,
                        idempotencyKey,
                        NOW
                )
        );
    }

    /**
     * TC03 - Reject negative payment amount.
     */
    @Test
    void shouldRejectNegativeAmount() {

        assertThrows(
                IllegalArgumentException.class,
                () -> Payment.create(
                        orderId,
                        new BigDecimal("-100000"),
                        idempotencyKey,
                        NOW
                )
        );
    }

    /**
     * TC04 - Reject null payment amount.
     */
    @Test
    void shouldRejectNullAmount() {

        assertThrows(
                IllegalArgumentException.class,
                () -> Payment.create(
                        orderId,
                        null,
                        idempotencyKey,
                        NOW
                )
        );
    }

    /**
     * TC05 - A payment must reference an order ID.
     */
    @Test
    void shouldRejectNullOrderId() {

        assertThrows(
                NullPointerException.class,
                () -> Payment.create(
                        null,
                        AMOUNT,
                        idempotencyKey,
                        NOW
                )
        );
    }

    /**
     * TC06 - Idempotency key must not be blank.
     */
    @Test
    void shouldRejectBlankIdempotencyKey() {

        assertThrows(
                IllegalArgumentException.class,
                () -> Payment.create(
                        orderId,
                        AMOUNT,
                        "   ",
                        NOW
                )
        );
    }

    /**
     * TC07 - Idempotency key must not be null.
     */
    @Test
    void shouldRejectNullIdempotencyKey() {

        assertThrows(
                IllegalArgumentException.class,
                () -> Payment.create(
                        orderId,
                        AMOUNT,
                        null,
                        NOW
                )
        );
    }

    /**
     * TC08 - Creation time must be supplied.
     */
    @Test
    void shouldRejectNullCreationTime() {

        assertThrows(
                NullPointerException.class,
                () -> Payment.create(
                        orderId,
                        AMOUNT,
                        idempotencyKey,
                        null
                )
        );
    }

    // ================================================
    // GROUP 2: PAYMENT PROCESSING
    // ================================================

    /**
     * TC09 - PENDING -> PROCESSING.
     */
    @Test
    void shouldStartProcessingPendingPayment() {

        startProcessing();

        assertTrue(payment.isProcessing());

        assertEquals(
                PROCESSING_AT,
                payment.getUpdatedAt()
        );

        assertFalse(payment.canProcess());
    }

    /**
     * TC10 - Reject repeated processing.
     */
    @Test
    void shouldRejectProcessingPaymentTwice() {

        startProcessing();

        assertThrows(
                IllegalStateException.class,
                () -> payment.startProcessing(
                        COMPLETED_AT
                )
        );

        assertTrue(payment.isProcessing());
    }

    /**
     * TC11 - PROCESSING -> SUCCEEDED.
     */
    @Test
    void shouldCompleteSuccessfulPayment() {

        completePayment();

        assertTrue(payment.isSucceeded());

        assertEquals(
                TRANSACTION_ID,
                payment.getGatewayTransactionId()
        );

        assertEquals(
                COMPLETED_AT,
                payment.getUpdatedAt()
        );

        assertNull(payment.getFailureReason());

        assertTrue(payment.canRefund());
    }

    /**
     * TC12 - Cannot succeed before processing begins.
     */
    @Test
    void shouldRejectSuccessForPendingPayment() {

        assertThrows(
                IllegalStateException.class,
                () -> payment.succeed(
                        TRANSACTION_ID,
                        COMPLETED_AT
                )
        );

        assertTrue(payment.isPending());
    }

    /**
     * TC13 - Successful payment requires
     * a valid gateway transaction ID.
     */
    @Test
    void shouldRejectSuccessWithoutTransactionId() {

        startProcessing();

        assertAll(

                () -> assertThrows(
                        IllegalArgumentException.class,
                        () -> payment.succeed(
                                null,
                                COMPLETED_AT
                        )
                ),

                () -> assertThrows(
                        IllegalArgumentException.class,
                        () -> payment.succeed(
                                "   ",
                                COMPLETED_AT
                        )
                )
        );

        assertTrue(payment.isProcessing());

        assertNull(
                payment.getGatewayTransactionId()
        );

        assertEquals(
                PROCESSING_AT,
                payment.getUpdatedAt()
        );
    }

    /**
     * TC14 - Reject repeated success transition.
     *
     * Domain rejects invalid transitions.
     * The application layer will handle duplicate events.
     */
    @Test
    void shouldRejectCompletingPaymentTwice() {

        completePayment();

        assertThrows(
                IllegalStateException.class,
                () -> payment.succeed(
                        "ANOTHER-TRANSACTION",
                        REFUNDED_AT
                )
        );

        assertEquals(
                TRANSACTION_ID,
                payment.getGatewayTransactionId()
        );
    }

    /**
     * TC15 - A successful payment cannot
     * start another charge.
     */
    @Test
    void shouldRejectReprocessingSuccessfulPayment() {

        completePayment();

        assertThrows(
                IllegalStateException.class,
                () -> payment.startProcessing(
                        REFUNDED_AT
                )
        );
    }

    // ================================================
    // GROUP 3: CONFIRMED PAYMENT FAILURE
    // ================================================

    /**
     * TC16 - PROCESSING -> FAILED.
     */
    @Test
    void shouldMarkPaymentAsFailed() {

        startProcessing();

        payment.fail(
                "INSUFFICIENT_FUNDS",
                COMPLETED_AT
        );

        assertTrue(payment.isFailed());

        assertEquals(
                "INSUFFICIENT_FUNDS",
                payment.getFailureReason()
        );

        assertEquals(
                COMPLETED_AT,
                payment.getUpdatedAt()
        );

        assertFalse(payment.canProcess());

        assertFalse(payment.canRefund());
    }

    /**
     * TC17 - Cannot fail an unprocessed payment.
     */
    @Test
    void shouldRejectFailureForPendingPayment() {

        assertThrows(
                IllegalStateException.class,
                () -> payment.fail(
                        "DECLINED",
                        COMPLETED_AT
                )
        );

        assertTrue(payment.isPending());
    }

    /**
     * TC18 - Failure reason is mandatory.
     */
    @Test
    void shouldRejectFailureWithoutReason() {

        startProcessing();

        assertThrows(
                IllegalArgumentException.class,
                () -> payment.fail(
                        " ",
                        COMPLETED_AT
                )
        );

        assertTrue(payment.isProcessing());

        assertNull(payment.getFailureReason());
    }

    /**
     * TC19 - A successful payment cannot
     * become a failed payment.
     */
    @Test
    void shouldRejectFailureAfterSuccess() {

        completePayment();

        assertThrows(
                IllegalStateException.class,
                () -> payment.fail(
                        "DECLINED",
                        REFUNDED_AT
                )
        );

        assertTrue(payment.isSucceeded());
    }

    // ================================================
    // GROUP 4: UNKNOWN OUTCOME & RECONCILIATION
    // ================================================

    /**
     * TC20 - Gateway timeout must become UNKNOWN,
     * not FAILED.
     */
    @Test
    void shouldMarkPaymentUnknownAfterTimeout() {

        startProcessing();

        payment.markUnknown(
                "GATEWAY_TIMEOUT",
                COMPLETED_AT
        );

        assertTrue(payment.isUnknown());

        assertFalse(payment.isFailed());

        assertTrue(
                payment.requiresReconciliation()
        );

        assertFalse(payment.canProcess());

        assertEquals(
                "GATEWAY_TIMEOUT",
                payment.getFailureReason()
        );

        System.out.println("""
                
                ========================================
                    PAYMENT TIMEOUT DOMAIN TEST
                ========================================
                Gateway response : TIMEOUT
                Payment status   : UNKNOWN
                Retry new charge : false
                Reconciliation   : required
                ========================================
                """);
    }

    /**
     * TC21 - UNKNOWN -> SUCCEEDED after
     * confirming the gateway transaction.
     */
    @Test
    void shouldResolveUnknownPaymentAsSucceeded() {

        startProcessing();

        payment.markUnknown(
                "GATEWAY_TIMEOUT",
                COMPLETED_AT
        );

        payment.succeed(
                TRANSACTION_ID,
                REFUNDED_AT
        );

        assertTrue(payment.isSucceeded());

        assertNull(payment.getFailureReason());

        assertEquals(
                TRANSACTION_ID,
                payment.getGatewayTransactionId()
        );

        assertFalse(
                payment.requiresReconciliation()
        );
    }

    /**
     * TC22 - UNKNOWN -> FAILED after confirming
     * that the payment was rejected.
     */
    @Test
    void shouldResolveUnknownPaymentAsFailed() {

        startProcessing();

        payment.markUnknown(
                "GATEWAY_TIMEOUT",
                COMPLETED_AT
        );

        payment.fail(
                "GATEWAY_CONFIRMED_DECLINED",
                REFUNDED_AT
        );

        assertTrue(payment.isFailed());

        assertEquals(
                "GATEWAY_CONFIRMED_DECLINED",
                payment.getFailureReason()
        );

        assertFalse(
                payment.requiresReconciliation()
        );
    }

    /**
     * TC23 - UNKNOWN must not initiate
     * another independent charge.
     */
    @Test
    void shouldRejectReprocessingUnknownPayment() {

        startProcessing();

        payment.markUnknown(
                "GATEWAY_TIMEOUT",
                COMPLETED_AT
        );

        assertThrows(
                IllegalStateException.class,
                () -> payment.startProcessing(
                        REFUNDED_AT
                )
        );

        assertTrue(payment.isUnknown());
    }

    /**
     * TC24 - Only PROCESSING can become UNKNOWN.
     */
    @Test
    void shouldRejectUnknownStatusForPendingPayment() {

        assertThrows(
                IllegalStateException.class,
                () -> payment.markUnknown(
                        "GATEWAY_TIMEOUT",
                        COMPLETED_AT
                )
        );

        assertTrue(payment.isPending());
    }

    // ================================================
    // GROUP 5: REFUND
    // ================================================

    /**
     * TC25 - SUCCEEDED -> REFUNDED.
     *
     * The domain records a confirmed refund.
     */
    @Test
    void shouldRefundSuccessfulPayment() {

        completePayment();

        payment.refund(REFUNDED_AT);

        assertTrue(payment.isRefunded());

        assertEquals(
                REFUNDED_AT,
                payment.getUpdatedAt()
        );

        assertEquals(
                TRANSACTION_ID,
                payment.getGatewayTransactionId()
        );

        assertFalse(payment.canRefund());
    }

    /**
     * TC26 - Cannot refund a pending payment.
     */
    @Test
    void shouldRejectRefundForPendingPayment() {

        assertThrows(
                IllegalStateException.class,
                () -> payment.refund(
                        REFUNDED_AT
                )
        );
    }

    /**
     * TC27 - Cannot refund a failed payment.
     */
    @Test
    void shouldRejectRefundForFailedPayment() {

        startProcessing();

        payment.fail(
                "DECLINED",
                COMPLETED_AT
        );

        assertThrows(
                IllegalStateException.class,
                () -> payment.refund(
                        REFUNDED_AT
                )
        );
    }

    /**
     * TC28 - Cannot record a refund twice.
     */
    @Test
    void shouldRejectRefundingPaymentTwice() {

        completePayment();

        payment.refund(REFUNDED_AT);

        assertThrows(
                IllegalStateException.class,
                () -> payment.refund(
                        REFUNDED_AT.plusSeconds(1)
                )
        );

        assertTrue(payment.isRefunded());
    }

    // ================================================
    // GROUP 6: TIMESTAMP INVARIANTS
    // ================================================

    /**
     * TC29 - Reject transitions that move
     * the updated timestamp backwards.
     */
    @Test
    void shouldRejectTransitionWithPastTimestamp() {

        startProcessing();

        assertThrows(
                IllegalArgumentException.class,
                () -> payment.succeed(
                        TRANSACTION_ID,
                        NOW
                )
        );

        assertTrue(payment.isProcessing());

        assertEquals(
                PROCESSING_AT,
                payment.getUpdatedAt()
        );
    }

    // ================================================
    // GROUP 7: PERSISTENCE REHYDRATION
    // ================================================

    /**
     * TC30 - Rehydrate a persisted payment without
     * changing its ID, state or version.
     */
    @Test
    void shouldRehydratePersistedPayment() {

        UUID persistedId = UUID.randomUUID();

        Payment restored = Payment.rehydrate(
                persistedId,
                orderId,
                AMOUNT,
                "VND",
                idempotencyKey,
                PaymentStatus.SUCCEEDED,
                TRANSACTION_ID,
                null,
                NOW,
                COMPLETED_AT,
                3L
        );

        assertAll(

                () -> assertEquals(
                        persistedId,
                        restored.getId()
                ),

                () -> assertEquals(
                        orderId,
                        restored.getOrderId()
                ),

                () -> assertTrue(
                        restored.isSucceeded()
                ),

                () -> assertEquals(
                        TRANSACTION_ID,
                        restored.getGatewayTransactionId()
                ),

                () -> assertEquals(
                        Long.valueOf(3L),
                        restored.getVersion()
                ),

                () -> assertEquals(
                        COMPLETED_AT,
                        restored.getUpdatedAt()
                ),

                () -> assertEquals(
                        AMOUNT,
                        restored.getAmount()
                )
        );
    }

    /**
     * TC31 - Reject inconsistent persisted state.
     *
     * A successful payment must have a gateway
     * transaction identifier.
     */
    @Test
    void shouldRejectInvalidRehydratedState() {

        assertThrows(
                IllegalArgumentException.class,
                () -> Payment.rehydrate(
                        UUID.randomUUID(),
                        orderId,
                        AMOUNT,
                        "VND",
                        idempotencyKey,
                        PaymentStatus.SUCCEEDED,
                        null,
                        null,
                        NOW,
                        COMPLETED_AT,
                        1L
                )
        );
    }

    // ================================================
    // GROUP 8: IMMUTABLE BUSINESS DATA
    // ================================================

    /**
     * TC32 - Payment identity and original amount
     * must remain unchanged throughout its lifecycle.
     */
    @Test
    void shouldPreserveOriginalPaymentData() {

        UUID originalId = payment.getId();

        completePayment();

        payment.refund(REFUNDED_AT);

        assertAll(

                () -> assertEquals(
                        originalId,
                        payment.getId()
                ),

                () -> assertEquals(
                        orderId,
                        payment.getOrderId()
                ),

                () -> assertEquals(
                        AMOUNT,
                        payment.getAmount()
                ),

                () -> assertEquals(
                        "VND",
                        payment.getCurrency()
                ),

                () -> assertEquals(
                        idempotencyKey,
                        payment.getIdempotencyKey()
                ),

                () -> assertEquals(
                        NOW,
                        payment.getCreatedAt()
                ),

                () -> assertTrue(
                        payment.isRefunded()
                )
        );

        System.out.println("""
                
                ========================================
                    PAYMENT DOMAIN LIFECYCLE TEST
                ========================================
                Initial status    : PENDING
                Processing status : PROCESSING
                Completed status  : SUCCEEDED
                Final status      : REFUNDED
                Original amount   : 12000000 VND
                Amount preserved  : true
                Identity preserved: true
                ========================================
                """);
    }
}
