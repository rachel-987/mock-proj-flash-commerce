package fstr.mock.flash_commerce.payment.integration;

import fstr.mock.flash_commerce.payment.application.dto.PaymentResponse;
import fstr.mock.flash_commerce.payment.exception.PaymentException;
import fstr.mock.flash_commerce.payment.application.port.out.PaymentGateway;
import fstr.mock.flash_commerce.payment.application.port.out.PaymentGatewayRequest;
import fstr.mock.flash_commerce.payment.application.port.out.PaymentGatewayResult;
import fstr.mock.flash_commerce.payment.domain.model.Payment;
import fstr.mock.flash_commerce.payment.domain.model.PaymentStatus;
import fstr.mock.flash_commerce.payment.infrastructure.persistence.PaymentJpaRepository;
import fstr.mock.flash_commerce.payment.application.port.out.OrderPaymentPort;
import fstr.mock.flash_commerce.payment.application.port.out.OrderPaymentSnapshot;
import fstr.mock.flash_commerce.payment.application.port.out.PaymentRepository;
import fstr.mock.flash_commerce.payment.application.service.PaymentService;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.mockito.ArgumentCaptor;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Queue;
import java.util.UUID;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Integration tests for Payment application workflow.
 * <p>
 * Real:
 * - PaymentService
 * - PostgreSQL
 * - Payment persistence
 * - Transaction management
 * <p>
 * Mocked:
 * - OrderPaymentPort
 * - External PaymentGateway
 */
@SpringBootTest(properties = {
        "app.payment.processing.enabled=true",
        "app.scheduling.enabled=false",
        "app.cache.product.invalidation.enabled=false",
        "spring.jpa.show-sql=false",
        "logging.level.org.hibernate.SQL=OFF"
})
class PaymentServiceIntegrationTest {

    private static final BigDecimal AMOUNT = new BigDecimal("12000000");

    @Autowired
    private PaymentService paymentService;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private PaymentJpaRepository jpaRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @MockitoBean
    private OrderPaymentPort orderPaymentPort;

    @MockitoBean
    private PaymentGateway paymentGateway;

    private TransactionTemplate transactionTemplate;

    private final List<UUID> testOrderIds = new ArrayList<>();

    private UUID orderId;

    private String transactionId;

    // ================================================
    // SETUP AND CLEANUP
    // ================================================

    @BeforeEach
    void setUp() {

        transactionTemplate = new TransactionTemplate(transactionManager);

        orderId = UUID.randomUUID();

        transactionId = "GW-" + UUID.randomUUID();

        testOrderIds.add(orderId);

        when(orderPaymentPort.findByOrderId(orderId))

                .thenReturn(Optional.of(new OrderPaymentSnapshot(orderId, AMOUNT, "VND", true)));

        when(paymentGateway.charge(any()))

                .thenReturn(PaymentGatewayResult.succeeded(transactionId));
    }

    @AfterEach
    void tearDown() {

        // Delete only payments created by this test.
        for (UUID id : testOrderIds) {

            paymentRepository.findByOrderId(id)

                    .ifPresent(payment -> jpaRepository.deleteById(payment.getId()));
        }

        testOrderIds.clear();
    }

    private Payment persistedPayment() {

        return paymentRepository.findByOrderId(orderId).orElseThrow();
    }

    private Payment createPendingPayment() {

        Payment payment = Payment.create(orderId, AMOUNT, "payment:" + orderId, Instant.now());

        return paymentRepository.save(payment);
    }

    // ================================================
    // GROUP 1: PAYMENT CREATION
    // ================================================

    /**
     * TC01 - Process and persist a successful payment.
     */
    @Test
    void shouldProcessSuccessfulPayment() {

        PaymentResponse response = paymentService.pay(orderId);

        assertEquals(PaymentStatus.SUCCEEDED, response.status());

        Payment persisted = persistedPayment();

        assertTrue(persisted.isSucceeded());

        assertEquals(transactionId, persisted.getGatewayTransactionId());

        assertEquals(response.id(), persisted.getId());

        verify(paymentGateway, times(1)).charge(any());
    }

    /**
     * TC02 - Missing orders must not create payments
     * or invoke the external payment gateway.
     */
    @Test
    void shouldRejectPaymentForMissingOrder() {

        when(orderPaymentPort.findByOrderId(orderId))

                .thenReturn(Optional.empty());

        PaymentException exception = assertThrows(PaymentException.class, () -> paymentService.pay(orderId));

        assertEquals(PaymentException.Code.ORDER_NOT_FOUND, exception.getCode());

        assertTrue(paymentRepository.findByOrderId(orderId).isEmpty());

        verifyNoInteractions(paymentGateway);
    }

    /**
     * TC03 - Orders that are not payable
     * must be rejected.
     */
    @Test
    void shouldRejectNonPayableOrder() {

        when(orderPaymentPort.findByOrderId(orderId))

                .thenReturn(Optional.of(new OrderPaymentSnapshot(orderId, AMOUNT, "VND", false)));

        PaymentException exception = assertThrows(PaymentException.class, () -> paymentService.pay(orderId));

        assertEquals(PaymentException.Code.ORDER_NOT_PAYABLE, exception.getCode());

        assertTrue(paymentRepository.findByOrderId(orderId).isEmpty());

        verifyNoInteractions(paymentGateway);
    }

    /**
     * TC04 - Charge amount must come from the
     * trusted order price snapshot.
     */
    @Test
    void shouldChargeAmountFromOrderSnapshot() {

        paymentService.pay(orderId);

        ArgumentCaptor<PaymentGatewayRequest> captor = ArgumentCaptor.forClass(PaymentGatewayRequest.class);

        verify(paymentGateway).charge(captor.capture());

        PaymentGatewayRequest request = captor.getValue();

        Payment persisted = persistedPayment();

        assertAll(

                () -> assertEquals(0, AMOUNT.compareTo(request.amount())),

                () -> assertEquals(orderId, request.orderId()),

                () -> assertEquals(persisted.getId(), request.paymentId()),

                () -> assertEquals("VND", request.currency()),

                () -> assertEquals("payment:" + orderId, request.idempotencyKey()));
    }

    // ================================================
    // GROUP 2: PAYMENT OUTCOMES
    // ================================================

    /**
     * TC05 - Confirmed business decline.
     */
    @Test
    void shouldPersistConfirmedPaymentFailure() {

        when(paymentGateway.charge(any()))

                .thenReturn(PaymentGatewayResult.failed("INSUFFICIENT_FUNDS"));

        PaymentResponse response = paymentService.pay(orderId);

        assertEquals(PaymentStatus.FAILED, response.status());

        Payment persisted = persistedPayment();

        assertTrue(persisted.isFailed());

        assertEquals("INSUFFICIENT_FUNDS", persisted.getFailureReason());
    }

    /**
     * TC06 - Timeout must persist UNKNOWN
     * instead of FAILED.
     */
    @Test
    void shouldPersistUnknownPaymentAfterTimeout() {

        when(paymentGateway.charge(any()))

                .thenReturn(PaymentGatewayResult.unknown("GATEWAY_COMMUNICATION_ERROR"));

        PaymentResponse response = paymentService.pay(orderId);

        assertEquals(PaymentStatus.UNKNOWN, response.status());

        Payment persisted = persistedPayment();

        assertTrue(persisted.isUnknown());

        assertTrue(persisted.requiresReconciliation());

        assertFalse(persisted.canProcess());
    }

    // ================================================
    // GROUP 3: IDEMPOTENCY
    // ================================================

    /**
     * TC07 - Duplicate requests after successful
     * payment must not cause another charge.
     */
    @Test
    void shouldReturnExistingSuccessfulPayment() {

        PaymentResponse first = paymentService.pay(orderId);

        PaymentResponse duplicate = paymentService.pay(orderId);

        assertEquals(first.id(), duplicate.id());

        assertEquals(PaymentStatus.SUCCEEDED, duplicate.status());

        verify(paymentGateway, times(1)).charge(any());
    }

    /**
     * TC08 - A definitively failed payment
     * must not be charged again automatically.
     */
    @Test
    void shouldNotReprocessFailedPayment() {

        when(paymentGateway.charge(any()))

                .thenReturn(PaymentGatewayResult.failed("DECLINED"));

        PaymentResponse first = paymentService.pay(orderId);

        PaymentResponse duplicate = paymentService.pay(orderId);

        assertEquals(first.id(), duplicate.id());

        assertEquals(PaymentStatus.FAILED, duplicate.status());

        verify(paymentGateway, times(1)).charge(any());
    }

    /**
     * TC09 - UNKNOWN payment requires reconciliation,
     * not another independent charge.
     */
    @Test
    void shouldNotRechargeUnknownPayment() {

        when(paymentGateway.charge(any()))

                .thenReturn(PaymentGatewayResult.unknown("TIMEOUT"));

        PaymentResponse first = paymentService.pay(orderId);

        PaymentResponse duplicate = paymentService.pay(orderId);

        assertEquals(first.id(), duplicate.id());

        assertEquals(PaymentStatus.UNKNOWN, duplicate.status());

        verify(paymentGateway, times(1)).charge(any());
    }

    /**
     * TC10 - Existing PENDING payment may be
     * claimed and processed.
     */
    @Test
    void shouldProcessExistingPendingPayment() {

        Payment pending = createPendingPayment();

        PaymentResponse response = paymentService.pay(orderId);

        assertEquals(pending.getId(), response.id());

        assertEquals(PaymentStatus.SUCCEEDED, response.status());

        verify(paymentGateway, times(1)).charge(any());
    }

    /**
     * TC11 - Existing payment amount must agree
     * with the trusted order snapshot.
     */
    @Test
    void shouldRejectPaymentAmountMismatch() {

        createPendingPayment();

        when(orderPaymentPort.findByOrderId(orderId))

                .thenReturn(Optional.of(new OrderPaymentSnapshot(orderId, new BigDecimal("15000000"), "VND", true)));

        PaymentException exception = assertThrows(PaymentException.class, () -> paymentService.pay(orderId));

        assertEquals(PaymentException.Code.PAYMENT_AMOUNT_MISMATCH, exception.getCode());

        assertTrue(persistedPayment().isPending());

        verifyNoInteractions(paymentGateway);
    }

    // ================================================
    // GROUP 4: TRANSACTION BOUNDARIES
    // ================================================

    /**
     * TC12 - The claim must be committed and visible
     * to another transaction before the gateway call.
     */
    @Test
    void shouldCommitClaimBeforeCallingGateway() {

        when(paymentGateway.charge(any()))

                .thenAnswer(invocation -> {

                    assertFalse(TransactionSynchronizationManager.isActualTransactionActive(), "Gateway must execute without DB transaction");

                    // Read from the database after TX1.
                    Payment claimed = persistedPayment();

                    assertTrue(claimed.isProcessing());

                    // The committed version is available.
                    assertNotNull(claimed.getVersion());

                    return PaymentGatewayResult.succeeded(transactionId);
                });

        PaymentResponse response = paymentService.pay(orderId);

        assertEquals(PaymentStatus.SUCCEEDED, response.status());

        System.out.println("""
                
                ========================================
                    PAYMENT TRANSACTION BOUNDARY TEST
                ========================================
                Claim committed before charge : true
                Gateway active DB transaction : false
                Final payment status          : SUCCEEDED
                ========================================
                """);
    }

    /**
     * TC13 - Calling payment orchestration inside
     * an existing transaction must be rejected.
     */
    @Test
    void shouldRejectActiveOuterTransaction() {

        transactionTemplate.executeWithoutResult(status -> {

            PaymentException exception = assertThrows(PaymentException.class, () -> paymentService.pay(orderId));

            assertEquals(PaymentException.Code.ACTIVE_TRANSACTION_NOT_ALLOWED, exception.getCode());
        });

        verifyNoInteractions(paymentGateway);

        assertTrue(paymentRepository.findByOrderId(orderId).isEmpty());
    }

    // ================================================
    // GROUP 5: RECONCILIATION
    // ================================================

    /**
     * TC14 - UNKNOWN payment becomes SUCCEEDED
     * after querying the original gateway transaction.
     */
    @Test
    void shouldReconcileUnknownPaymentAsSucceeded() {

        when(paymentGateway.charge(any()))

                .thenReturn(PaymentGatewayResult.unknown("TIMEOUT"));

        PaymentResponse initial = paymentService.pay(orderId);

        assertEquals(PaymentStatus.UNKNOWN, initial.status());

        when(paymentGateway.findByIdempotencyKey("payment:" + orderId)).thenAnswer(invocation -> {

            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());

            return PaymentGatewayResult.succeeded(transactionId);
        });

        PaymentResponse reconciled = paymentService.reconcile(initial.id());

        assertEquals(PaymentStatus.SUCCEEDED, reconciled.status());

        assertTrue(persistedPayment().isSucceeded());

        verify(paymentGateway, times(1)).charge(any());

        verify(paymentGateway, times(1)).findByIdempotencyKey("payment:" + orderId);

        System.out.println("""
                
                ========================================
                    PAYMENT SERVICE RECONCILIATION TEST
                ========================================
                Initial DB status : UNKNOWN
                Final DB status   : SUCCEEDED
                Charge calls      : 1
                Status lookups    : 1
                Additional charge : false
                ========================================
                """);
    }

    /**
     * TC15 - Reconciliation may confirm a decline.
     */
    @Test
    void shouldReconcileUnknownPaymentAsFailed() {

        when(paymentGateway.charge(any()))

                .thenReturn(PaymentGatewayResult.unknown("TIMEOUT"));

        PaymentResponse initial = paymentService.pay(orderId);

        when(paymentGateway.findByIdempotencyKey(anyString())).thenReturn(PaymentGatewayResult.failed("GATEWAY_CONFIRMED_DECLINED"));

        PaymentResponse reconciled = paymentService.reconcile(initial.id());

        assertEquals(PaymentStatus.FAILED, reconciled.status());

        assertTrue(persistedPayment().isFailed());

        verify(paymentGateway, times(1)).charge(any());
    }

    /**
     * TC16 - Missing gateway transaction is not
     * sufficient proof of payment failure.
     */
    @Test
    void shouldKeepUnknownWhenLookupIsUncertain() {

        when(paymentGateway.charge(any()))

                .thenReturn(PaymentGatewayResult.unknown("TIMEOUT"));

        PaymentResponse initial = paymentService.pay(orderId);

        when(paymentGateway.findByIdempotencyKey(anyString())).thenReturn(PaymentGatewayResult.unknown("GATEWAY_TRANSACTION_NOT_FOUND"));

        PaymentResponse reconciled = paymentService.reconcile(initial.id());

        assertEquals(PaymentStatus.UNKNOWN, reconciled.status());

        assertTrue(persistedPayment().isUnknown());

        verify(paymentGateway, times(1)).charge(any());
    }

    /**
     * TC17 - A successful payment requires no
     * further reconciliation call.
     */
    @Test
    void shouldSkipReconciliationForSuccessfulPayment() {

        PaymentResponse successful = paymentService.pay(orderId);

        PaymentResponse result = paymentService.reconcile(successful.id());

        assertEquals(PaymentStatus.SUCCEEDED, result.status());

        verify(paymentGateway, never()).findByIdempotencyKey(anyString());
    }

    // ================================================
    // GROUP 6: RECOVERY
    // ================================================

    /**
     * TC18 - Simulate a failure after the external
     * charge but before the result is persisted.
     * <p>
     * The committed PROCESSING payment can later
     * be resolved without another charge.
     */
    @Test
    void shouldRecoverProcessingPaymentAfterInterruptedWorkflow() {

        AtomicInteger simulatedCharges = new AtomicInteger();

        when(paymentGateway.charge(any()))

                .thenAnswer(invocation -> {

                    simulatedCharges.incrementAndGet();

                    throw new IllegalStateException("Simulated application failure");
                });

        assertThrows(IllegalStateException.class, () -> paymentService.pay(orderId));

        Payment stuck = persistedPayment();

        assertTrue(stuck.isProcessing());

        when(paymentGateway.findByIdempotencyKey(anyString())).thenReturn(PaymentGatewayResult.succeeded(transactionId));

        PaymentResponse recovered = paymentService.reconcile(stuck.getId());

        assertEquals(PaymentStatus.SUCCEEDED, recovered.status());

        assertEquals(1, simulatedCharges.get());

        verify(paymentGateway, times(1)).charge(any());

        System.out.println("""
                
                ========================================
                    PAYMENT WORKFLOW RECOVERY TEST
                ========================================
                Simulated workflow failure : true
                Committed state            : PROCESSING
                Reconciliation result      : SUCCEEDED
                Simulated charges          : 1
                Additional charge          : false
                ========================================
                """);
    }

    // ================================================
    // GROUP 7: CONCURRENT PAYMENT
    // ================================================

    /**
     * TC19 - Concurrent creation and processing
     * must produce exactly one gateway invocation.
     */
    @Test
    void shouldChargeOnlyOnceForConcurrentRequests() throws Exception {

        assertConcurrentPaymentRequests();
    }

    /**
     * TC20 - Concurrent requests against an existing
     * PENDING payment must also charge only once.
     */
    @Test
    void shouldChargeOnlyOnceForExistingPendingPayment() throws Exception {

        createPendingPayment();

        assertConcurrentPaymentRequests();
    }

    private void assertConcurrentPaymentRequests() throws Exception {

        int requests = 100;

        int threads = 20;

        AtomicInteger gatewayCalls = new AtomicInteger();

        AtomicInteger successfulResponses = new AtomicInteger();

        AtomicInteger processingResponses = new AtomicInteger();

        Queue<Throwable> failures = new ConcurrentLinkedQueue<>();

        Queue<UUID> returnedPaymentIds = new ConcurrentLinkedQueue<>();

        when(paymentGateway.charge(any()))

                .thenAnswer(invocation -> {

                    gatewayCalls.incrementAndGet();

                    assertFalse(TransactionSynchronizationManager.isActualTransactionActive());

                    Payment persisted = persistedPayment();

                    assertTrue(persisted.isProcessing());

                    // Simulate a slow external payment.
                    Thread.sleep(200);

                    return PaymentGatewayResult.succeeded(transactionId);
                });

        ExecutorService executor = Executors.newFixedThreadPool(threads);

        CountDownLatch ready = new CountDownLatch(threads);

        CountDownLatch start = new CountDownLatch(1);

        List<Future<?>> futures = new ArrayList<>();

        try {

            for (int i = 0; i < requests; i++) {

                futures.add(

                        executor.submit(() -> {

                            ready.countDown();

                            try {

                                start.await();

                                PaymentResponse response = paymentService.pay(orderId);

                                returnedPaymentIds.add(response.id());

                                if (response.status() == PaymentStatus.SUCCEEDED) {

                                    successfulResponses.incrementAndGet();

                                } else if (response.status() == PaymentStatus.PROCESSING) {

                                    processingResponses.incrementAndGet();

                                } else {

                                    failures.add(new AssertionError("Unexpected status: " + response.status()));
                                }

                            } catch (Throwable ex) {

                                failures.add(ex);

                                if (ex instanceof InterruptedException) {

                                    Thread.currentThread().interrupt();
                                }
                            }
                        }));
            }

            assertTrue(ready.await(5, TimeUnit.SECONDS));

            long started = System.nanoTime();

            start.countDown();

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);

            for (Future<?> future : futures) {

                long remaining = deadline - System.nanoTime();

                assertTrue(remaining > 0, "Concurrency test timed out");

                future.get(remaining, TimeUnit.NANOSECONDS);
            }

            double durationMs = (System.nanoTime() - started) / 1_000_000.0;

            Payment persisted = persistedPayment();

            long uniquePaymentIds = returnedPaymentIds.stream().distinct().count();

            failures.forEach(Throwable::printStackTrace);

            System.out.println("""
                    
                    ========================================
                        CONCURRENT PAYMENT SERVICE TEST
                    ========================================
                    Total requests       : %d
                    Threads              : %d
                    Gateway calls        : %d
                    Unique payment IDs   : %d
                    SUCCEEDED responses  : %d
                    PROCESSING responses : %d
                    System errors        : %d
                    Final DB status      : %s
                    Duration             : %.2f ms
                    ========================================
                    """.formatted(requests, threads, gatewayCalls.get(), uniquePaymentIds, successfulResponses.get(), processingResponses.get(), failures.size(), persisted.getStatus(), durationMs));

            assertAll(

                    () -> assertEquals(1, gatewayCalls.get(), "Only one gateway invocation is allowed"),

                    () -> assertEquals(1L, uniquePaymentIds),

                    () -> assertEquals(requests, successfulResponses.get() + processingResponses.get()),

                    () -> assertTrue(failures.isEmpty(), "Unexpected concurrency failures"),

                    () -> assertTrue(persisted.isSucceeded()));

        } finally {

            start.countDown();

            executor.shutdownNow();

            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    // ================================================
    // GROUP 8: QUERY USE CASES
    // ================================================

    /**
     * TC21 - Query payment by payment identifier.
     */
    @Test
    void shouldGetPaymentById() {

        PaymentResponse created = paymentService.pay(orderId);

        PaymentResponse found = paymentService.getById(created.id());

        assertEquals(created.id(), found.id());

        assertEquals(PaymentStatus.SUCCEEDED, found.status());
    }

    /**
     * TC22 - Query payment by order identifier.
     */
    @Test
    void shouldGetPaymentByOrderId() {

        PaymentResponse created = paymentService.pay(orderId);

        PaymentResponse found = paymentService.getByOrderId(orderId);

        assertEquals(created.id(), found.id());
    }

    /**
     * TC23 - Reject querying a missing payment.
     */
    @Test
    void shouldRejectMissingPayment() {

        PaymentException exception = assertThrows(PaymentException.class, () -> paymentService.getById(UUID.randomUUID()));

        assertEquals(PaymentException.Code.PAYMENT_NOT_FOUND, exception.getCode());
    }
}
