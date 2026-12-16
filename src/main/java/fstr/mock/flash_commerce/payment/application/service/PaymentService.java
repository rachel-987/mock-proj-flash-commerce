package fstr.mock.flash_commerce.payment.application.service;

import fstr.mock.flash_commerce.payment.application.dto.PaymentResponse;
import fstr.mock.flash_commerce.payment.exception.PaymentException;
import fstr.mock.flash_commerce.payment.application.port.out.PaymentGateway;
import fstr.mock.flash_commerce.payment.application.port.out.PaymentGatewayRequest;
import fstr.mock.flash_commerce.payment.application.port.out.PaymentGatewayResult;
import fstr.mock.flash_commerce.payment.domain.model.Payment;
import fstr.mock.flash_commerce.payment.application.port.out.OrderPaymentPort;
import fstr.mock.flash_commerce.payment.application.port.out.OrderPaymentSnapshot;
import fstr.mock.flash_commerce.payment.application.port.out.PaymentRepository;
import fstr.mock.flash_commerce.payment.application.event.PaymentSucceededEvent;
import fstr.mock.flash_commerce.payment.application.event.PaymentFailedEvent;
import fstr.mock.flash_commerce.payment.application.port.out.PaymentEventPort;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;

import org.springframework.stereotype.Service;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import static fstr.mock.flash_commerce.payment.exception.PaymentException.Code.*;

/**
 * Application service responsible for orchestrating
 * payment use cases.
 * <p>
 * Transaction boundaries:
 * <p>
 * TX1: Validate order, create and claim payment.
 * HTTP: Charge gateway outside database transaction.
 * TX2: Persist the confirmed or uncertain outcome.
 * <p>
 * Do not annotate this entire class with @Transactional.
 */
@Service
@ConditionalOnProperty(name = "app.payment.processing.enabled", havingValue = "true")
public class PaymentService {

    // Opt-in migration: keep existing synchronous behavior by default.
    // In Saga mode, the durable outbox event drives the downstream transaction.
    @org.springframework.beans.factory.annotation.Value("${app.saga.enabled:false}")
    private boolean sagaEnabled;

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    private final PaymentRepository paymentRepository;

    private final OrderPaymentPort orderPaymentPort;

    private final PaymentGateway paymentGateway;

    private final TransactionTemplate transactionTemplate;

    private final PaymentEventPort paymentEventPort;

    public PaymentService(PaymentRepository paymentRepository, OrderPaymentPort orderPaymentPort, PaymentGateway paymentGateway, PlatformTransactionManager transactionManager, PaymentEventPort paymentEventPort) {

        this.paymentRepository = paymentRepository;

        this.orderPaymentPort = orderPaymentPort;

        this.paymentGateway = paymentGateway;

        this.transactionTemplate = new TransactionTemplate(transactionManager);

        this.paymentEventPort = paymentEventPort;

        this.transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
    }

    // ================================================
    // PAYMENT ORCHESTRATION
    // ================================================

    /**
     * Process the payment associated with an order.
     * <p>
     * Duplicate requests return the existing payment.
     * Only the worker that successfully commits the
     * payment claim may invoke the external gateway.
     */
    public PaymentResponse pay(UUID orderId) {

        Objects.requireNonNull(orderId, "Order ID is required");

        requireNoActiveTransaction();

        ClaimResult claim;

        try {

            // TX1: Prepare and claim payment.
            claim = Objects.requireNonNull(transactionTemplate.execute(status -> prepareAndClaim(orderId)));

        } catch (OptimisticLockingFailureException ex) {

            // The failed transaction has already ended.
            // Read the winner's committed payment state.
            return reloadAfterConflict(orderId, ex);

        } catch (DataIntegrityViolationException ex) {

            // Concurrent insertion may violate the
            // unique order ID or idempotency constraint.
            return reloadAfterConflict(orderId, ex);
        }

        if (!claim.claimed()) {

            return PaymentResponse.from(claim.payment());
        }

        Payment claimedPayment = claim.payment();

        // TX1 has committed successfully.
        // No active database transaction is allowed here.
        requireNoActiveTransaction();

        // External HTTP call outside the transaction.
        PaymentGatewayResult gatewayResult = invokeGateway(claimedPayment);

        // TX2: Persist the gateway result.
        return persistResult(claimedPayment.getId(), gatewayResult);
    }

    // ================================================
    // TRANSACTION 1: PREPARE AND CLAIM
    // ================================================

    private ClaimResult prepareAndClaim(UUID orderId) {

        // 1. Serialize payment preparation using
        //    the order's pessimistic write lock.
        Optional<OrderPaymentSnapshot> lockedOrder = orderPaymentPort.findByOrderId(orderId);

        // 2. Read payment after acquiring the order lock.
        Optional<Payment> existing = paymentRepository.findByOrderId(orderId);

        // 3. Return existing non-pending payments.
        if (existing.isPresent() && !existing.get().canProcess()) {

            return new ClaimResult(existing.get(), false);
        }

        // 4. Validate the trusted order snapshot.
        OrderPaymentSnapshot order = loadPayableOrder(orderId, lockedOrder);

        Payment payment;

        if (existing.isPresent()) {

            payment = existing.get();

            validatePaymentAmount(payment, order);

        } else {

            payment = Payment.create(

                    order.orderId(),

                    order.amount(),

                    buildIdempotencyKey(orderId),

                    now());
        }

        // 5. Protect the order reservation.
        orderPaymentPort.claimForPayment(orderId);

        // 6. Claim payment in the same transaction.
        payment.startProcessing(transitionTime(payment));

        Payment saved = paymentRepository.save(payment);

        return new ClaimResult(saved, true);
    }

    private OrderPaymentSnapshot loadPayableOrder(UUID orderId, Optional<OrderPaymentSnapshot> lockedOrder) {

        OrderPaymentSnapshot order = lockedOrder.orElseThrow(() -> new PaymentException(ORDER_NOT_FOUND, "Order not found: " + orderId));

        if (!orderId.equals(order.orderId())) {
            throw new PaymentException(INVALID_ORDER_SNAPSHOT, "Order snapshot identity mismatch");
        }

        if (!order.payable()) {
            throw new PaymentException(ORDER_NOT_PAYABLE, "Order is not eligible for payment");
        }

        return order;
    }

    private void validatePaymentAmount(Payment payment, OrderPaymentSnapshot order) {

        boolean amountMatches = payment.getAmount().compareTo(order.amount()) == 0;

        boolean currencyMatches = payment.getCurrency().equals(order.currency());

        if (!amountMatches || !currencyMatches) {
            throw new PaymentException(PAYMENT_AMOUNT_MISMATCH, "Payment does not match order snapshot");
        }
    }

    /**
     * Recover from a concurrent database conflict.
     * <p>
     * A committed payment must exist and must already
     * have been claimed before returning it.
     * <p>
     * Unrelated persistence errors are not suppressed.
     */
    private PaymentResponse reloadAfterConflict(UUID orderId, RuntimeException originalException) {

        Optional<Payment> existing = paymentRepository.findByOrderId(orderId);

        if (existing.isEmpty() || existing.get().isPending()) {

            throw originalException;
        }

        Payment payment = existing.get();

        log.debug("Payment already claimed. orderId={}, status={}", orderId, payment.getStatus());

        return PaymentResponse.from(payment);
    }

    // ================================================
    // EXTERNAL PAYMENT CALL
    // ================================================

    private PaymentGatewayResult invokeGateway(Payment payment) {

        PaymentGatewayRequest request = new PaymentGatewayRequest(

                payment.getId(),

                payment.getOrderId(),

                payment.getAmount(),

                payment.getCurrency(),

                payment.getIdempotencyKey());

        // Expected HTTP failures are already converted
        // to UNKNOWN by HttpPaymentGatewayAdapter.
        //
        // Unexpected programming errors are not caught
        // here. They require investigation and recovery.
        PaymentGatewayResult result = paymentGateway.charge(request);

        if (result == null) {

            return PaymentGatewayResult.unknown("EMPTY_GATEWAY_RESULT");
        }

        return result;
    }

    // ================================================
    // TRANSACTION 2: RECORD RESULT
    // ================================================

    private PaymentResponse persistResult(UUID paymentId, PaymentGatewayResult result) {

        try {

            return Objects.requireNonNull(

                    transactionTemplate.execute(status -> recordResult(paymentId, result)));

        } catch (OptimisticLockingFailureException ex) {

            // Another worker may have completed
            // reconciliation before this result arrived.
            //
            // Re-read in a new transaction boundary.
            return Objects.requireNonNull(

                    transactionTemplate.execute(status -> recordResult(paymentId, result)));
        }
    }

    private PaymentResponse recordResult(UUID paymentId, PaymentGatewayResult result) {

        Payment payment = loadPayment(paymentId);

        // Do not overwrite a confirmed terminal state.
        if (payment.isSucceeded() || payment.isFailed() || payment.isRefunded()) {

            validateTerminalResult(payment, result);

            return PaymentResponse.from(payment);
        }

        if (!payment.isProcessing() && !payment.isUnknown()) {

            throw new PaymentException(PAYMENT_CONFLICT, "Payment is not awaiting a gateway result");
        }

        Instant timestamp = transitionTime(payment);

        switch (result.status()) {

            case SUCCEEDED -> payment.succeed(

                    result.transactionId(),

                    timestamp);

            case FAILED -> payment.fail(

                    result.reason(),

                    timestamp);

            case UNKNOWN -> {

                if (payment.isUnknown()) {

                    return PaymentResponse.from(payment);
                }

                payment.markUnknown(

                        result.reason(),

                        timestamp);
            }
        }


        // Persist the confirmed gateway outcome.
        //
        // saveAndFlush in the persistence adapter helps detect
        // optimistic locking conflicts before downstream updates.
        //
        // IMPORTANT:
        // This does not commit the transaction. Payment, order,
        // inventory and outbox changes still belong to TX2.
        Payment saved = paymentRepository.save(payment);

        switch (saved.getStatus()) {

            case SUCCEEDED -> {

                // Confirm the order and its reservations.
                //
                // The current modular monolith keeps these changes
                // inside the same PostgreSQL transaction.
                // In Saga mode, Order consumes the committed payment event.
                if (!sagaEnabled) {
                    orderPaymentPort.completePayment(saved.getOrderId());
                }

                // Record the integration event only after all
                // synchronous business operations succeed.
                //
                // If event insertion fails, the entire TX2
                // transaction must roll back.
                recordPaymentSucceededEvent(saved);
            }

            case FAILED -> {

                // Release inventory and flash sale reservations
                // only for a definitive payment failure.
                // In Saga mode, Order consumes the committed payment event.
                if (!sagaEnabled) {
                    orderPaymentPort.failPayment(saved.getOrderId());
                }

                // The payment failure and compensation result
                // must commit atomically with the outgoing event.
                recordPaymentFailedEvent(saved);
            }

            case UNKNOWN -> {

                // Do not emit a definitive payment outcome.
                //
                // The payment gateway may have charged the customer
                // even when the application did not receive a response.
                //
                // Keep the existing reservation and wait for
                // reconciliation.
            }

            default ->
                    throw new PaymentException(PaymentException.Code.PAYMENT_CONFLICT, "Unexpected payment result state: " + saved.getStatus());
        }

        return PaymentResponse.from(saved);
    }

    /**
     * Detect contradictory definitive gateway outcomes.
     * <p>
     * A timeout arriving after a confirmed success
     * is not itself a contradictory definitive result.
     */
    private void validateTerminalResult(Payment payment, PaymentGatewayResult result) {

        if (result.isUnknown()) {

            return;
        }

        if (payment.isSucceeded() || payment.isRefunded()) {

            if (result.isFailed() || !Objects.equals(payment.getGatewayTransactionId(), result.transactionId())) {

                throw new PaymentException(PAYMENT_CONFLICT, "Conflicting gateway outcome");
            }
        }

        if (payment.isFailed() && result.isSucceeded()) {

            throw new PaymentException(PAYMENT_CONFLICT, "Gateway reported success for failed payment");
        }
    }

    // ================================================
    // RECONCILIATION
    // ================================================

    /**
     * Query the gateway for the actual outcome of
     * a PROCESSING or UNKNOWN payment.
     * <p>
     * This method never submits a new charge.
     */
    public PaymentResponse reconcile(UUID paymentId) {

        requireNoActiveTransaction();

        Payment payment = loadPayment(paymentId);

        if (!payment.isUnknown() && !payment.isProcessing()) {

            return PaymentResponse.from(payment);
        }

        requireNoActiveTransaction();

        // Read-only HTTP operation outside DB transaction.
        PaymentGatewayResult result = paymentGateway.findByIdempotencyKey(payment.getIdempotencyKey());

        if (result == null || result.isUnknown()) {

            // A missing or uncertain lookup result is
            // not proof that the charge has failed.
            return PaymentResponse.from(loadPayment(paymentId));
        }

        return persistResult(paymentId, result);
    }

    // ================================================
    // QUERY OPERATIONS
    // ================================================

    public PaymentResponse getById(UUID paymentId) {

        return PaymentResponse.from(loadPayment(paymentId));
    }

    public PaymentResponse getByOrderId(UUID orderId) {

        return paymentRepository.findByOrderId(orderId)

                .map(PaymentResponse::from)

                .orElseThrow(() -> new PaymentException(PAYMENT_NOT_FOUND, "Payment not found for order: " + orderId));
    }

    private Payment loadPayment(UUID paymentId) {

        return paymentRepository.findById(paymentId)

                .orElseThrow(() -> new PaymentException(PAYMENT_NOT_FOUND, "Payment not found: " + paymentId));
    }

    // ================================================
    // TRANSACTION BOUNDARY PROTECTION
    // ================================================

    private void requireNoActiveTransaction() {

        if (TransactionSynchronizationManager.isActualTransactionActive()) {

            throw new PaymentException(ACTIVE_TRANSACTION_NOT_ALLOWED, "Payment orchestration must run outside " + "an existing database transaction");
        }
    }

    // ================================================
    // INTERNAL HELPERS
    // ================================================

    private String buildIdempotencyKey(UUID orderId) {

        // Stable key: retries for the same order
        // must refer to the same logical charge.
        return "payment:" + orderId;
    }

    private Instant now() {

        // Align with PostgreSQL timestamp precision.
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    private Instant transitionTime(Payment payment) {

        Instant current = now();

        // Prevent small clock regressions from
        // violating the aggregate timestamp invariant.
        return current.isBefore(payment.getUpdatedAt())

                ? payment.getUpdatedAt()

                : current;
    }

    /**
     * Internal result indicating whether this worker
     * owns the committed payment claim.
     */
    private record ClaimResult(

            Payment payment,

            boolean claimed

    ) {
    }


    /**
     * Record an integration event representing a confirmed
     * successful payment transition.
     * <p>
     * This method must execute inside the existing TX2
     * transaction. It must not start a separate transaction.
     */
    private void recordPaymentSucceededEvent(Payment payment) {

        var event = new PaymentSucceededEvent(payment.getId(), payment.getOrderId(), payment.getAmount(), payment.getCurrency(), payment.getGatewayTransactionId());

        // Use the actual payment transition timestamp.
        // The outbox enqueue time is stored separately.
        paymentEventPort.recordSucceeded(event, payment.getUpdatedAt());
    }

    /**
     * Record a definitive payment failure.
     * <p>
     * UNKNOWN outcomes must never reach this method.
     */
    private void recordPaymentFailedEvent(Payment payment) {

        var event = new PaymentFailedEvent(payment.getId(), payment.getOrderId(), payment.getAmount(), payment.getCurrency(), payment.getFailureReason());

        paymentEventPort.recordFailed(event, payment.getUpdatedAt());
    }

}
