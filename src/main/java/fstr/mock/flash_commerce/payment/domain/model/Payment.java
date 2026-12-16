package fstr.mock.flash_commerce.payment.domain.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Payment Aggregate Root.
 * <p>
 * Responsibilities:
 * <p>
 * 1. Protect payment business invariants.
 * 2. Manage valid payment state transitions.
 * 3. Preserve the original order amount.
 * 4. Track gateway transaction information.
 * 5. Represent uncertain payment outcomes.
 * <p>
 * This domain model is independent of Spring,
 * JPA, Redis, Kafka and external payment gateways.
 */
public class Payment {

    // ================================================
    // IMMUTABLE FIELDS
    // ================================================

    private final UUID id;

    private final UUID orderId;

    private final BigDecimal amount;

    private final String currency;

    private final String idempotencyKey;

    private final Instant createdAt;

    // ================================================
    // MUTABLE DOMAIN STATE
    // ================================================

    private PaymentStatus status;

    private String gatewayTransactionId;

    private String failureReason;

    private Instant updatedAt;

    // Null represents a newly created aggregate.
    // The persistence adapter manages this version.
    private final Long version;

    // ================================================
    // PRIVATE CONSTRUCTOR
    // ================================================

    private Payment(UUID id, UUID orderId, BigDecimal amount, String currency, String idempotencyKey, PaymentStatus status, String gatewayTransactionId, String failureReason, Instant createdAt, Instant updatedAt, Long version) {

        this.id = Objects.requireNonNull(id, "Payment ID is required");

        this.orderId = Objects.requireNonNull(orderId, "Order ID is required");

        // Validate monetary amount.
        if (amount == null || amount.signum() <= 0) {

            throw new IllegalArgumentException("Payment amount must be greater than zero");
        }

        this.amount = amount;

        // FlashCommerce currently supports VND only.
        if (!"VND".equals(currency)) {

            throw new IllegalArgumentException("Unsupported payment currency");
        }

        this.currency = currency;

        this.idempotencyKey = requireText(idempotencyKey, "Idempotency key is required");

        this.status = Objects.requireNonNull(status, "Payment status is required");

        this.gatewayTransactionId = gatewayTransactionId;

        this.failureReason = failureReason;

        this.createdAt = Objects.requireNonNull(createdAt, "Created time is required");

        this.updatedAt = Objects.requireNonNull(updatedAt, "Updated time is required");

        if (updatedAt.isBefore(createdAt)) {

            throw new IllegalArgumentException("Updated time cannot precede created time");
        }

        // Do not unbox a nullable Long version.
        if (version != null && version < 0) {

            throw new IllegalArgumentException("Version cannot be negative");
        }

        this.version = version;

        validateState();
    }

    // ================================================
    // FACTORY METHOD
    // ================================================

    /**
     * Create a new payment for an existing order.
     * <p>
     * The application service must supply the amount
     * from the persisted order price snapshot.
     * <p>
     * Newly created payments always start as PENDING.
     */
    public static Payment create(UUID orderId, BigDecimal amount, String idempotencyKey, Instant now) {

        return new Payment(UUID.randomUUID(), orderId, amount, "VND", idempotencyKey, PaymentStatus.PENDING, null, null, now, now, null);
    }

    // ================================================
    // REHYDRATION
    // ================================================

    /**
     * Restore an existing payment from persistence.
     * <p>
     * Unlike create(), this method does not generate
     * a new ID or reset the payment status.
     */
    public static Payment rehydrate(UUID id, UUID orderId, BigDecimal amount, String currency, String idempotencyKey, PaymentStatus status, String gatewayTransactionId, String failureReason, Instant createdAt, Instant updatedAt, Long version) {

        return new Payment(id, orderId, amount, currency, idempotencyKey, status, gatewayTransactionId, failureReason, createdAt, updatedAt, version);
    }

    // ================================================
    // BUSINESS BEHAVIOR
    // ================================================

    /**
     * PENDING -> PROCESSING.
     * <p>
     * Called before invoking the external gateway.
     */
    public void startProcessing(Instant now) {

        requireStatus(PaymentStatus.PENDING);

        validateTransitionTime(now);

        this.status = PaymentStatus.PROCESSING;

        this.updatedAt = now;
    }

    /**
     * PROCESSING / UNKNOWN -> SUCCEEDED.
     * <p>
     * Only call this method after the gateway
     * has confirmed a successful payment.
     */
    public void succeed(String gatewayTransactionId, Instant now) {

        requireStatus(PaymentStatus.PROCESSING, PaymentStatus.UNKNOWN);

        validateTransitionTime(now);

        String transactionId = requireText(gatewayTransactionId, "Gateway transaction ID is required");

        this.gatewayTransactionId = transactionId;

        this.failureReason = null;

        this.status = PaymentStatus.SUCCEEDED;

        this.updatedAt = now;
    }

    /**
     * PROCESSING / UNKNOWN -> FAILED.
     * <p>
     * Only use FAILED when payment failure
     * has been definitively confirmed.
     * <p>
     * A network timeout is not a confirmed failure.
     */
    public void fail(String reason, Instant now) {

        requireStatus(PaymentStatus.PROCESSING, PaymentStatus.UNKNOWN);

        validateTransitionTime(now);

        String validatedReason = requireText(reason, "Payment failure reason is required");

        this.failureReason = validatedReason;

        this.status = PaymentStatus.FAILED;

        this.updatedAt = now;
    }

    /**
     * PROCESSING -> UNKNOWN.
     * <p>
     * Used when a timeout or communication failure
     * prevents us from determining the final outcome.
     */
    public void markUnknown(String reason, Instant now) {

        requireStatus(PaymentStatus.PROCESSING);

        validateTransitionTime(now);

        String validatedReason = requireText(reason, "Unknown payment reason is required");

        this.failureReason = validatedReason;

        this.status = PaymentStatus.UNKNOWN;

        this.updatedAt = now;
    }

    /**
     * SUCCEEDED -> REFUNDED.
     * <p>
     * This records an already confirmed full refund.
     * It does not invoke the external payment gateway.
     */
    public void refund(Instant now) {

        requireStatus(PaymentStatus.SUCCEEDED);

        validateTransitionTime(now);

        this.status = PaymentStatus.REFUNDED;

        this.updatedAt = now;
    }

    // ================================================
    // BUSINESS STATE QUERIES
    // ================================================

    public boolean isPending() {

        return status == PaymentStatus.PENDING;
    }

    public boolean isProcessing() {

        return status == PaymentStatus.PROCESSING;
    }

    public boolean isSucceeded() {

        return status == PaymentStatus.SUCCEEDED;
    }

    public boolean isFailed() {

        return status == PaymentStatus.FAILED;
    }

    public boolean isUnknown() {

        return status == PaymentStatus.UNKNOWN;
    }

    public boolean isRefunded() {

        return status == PaymentStatus.REFUNDED;
    }

    /**
     * Whether automatic charge processing
     * can begin for this payment.
     * <p>
     * UNKNOWN requires reconciliation,
     * not a new independent charge.
     */
    public boolean canProcess() {

        return isPending();
    }

    public boolean canRefund() {

        return isSucceeded();
    }

    public boolean requiresReconciliation() {

        return isUnknown();
    }

    // ================================================
    // INVARIANT VALIDATION
    // ================================================

    /**
     * Validate the consistency of a restored
     * or newly created domain state.
     */
    private void validateState() {

        if (isSucceeded() || isRefunded()) {

            requireText(gatewayTransactionId, "Successful payment requires gateway transaction ID");
        }

        if (isFailed() || isUnknown()) {

            requireText(failureReason, "Failed or unknown payment requires a reason");
        }
    }

    /**
     * Reject invalid payment state transitions.
     */
    private void requireStatus(PaymentStatus... allowedStatuses) {

        for (PaymentStatus allowed : allowedStatuses) {

            if (this.status == allowed) {

                return;
            }
        }

        throw new IllegalStateException("Invalid payment transition from status: " + this.status);
    }

    /**
     * Prevent state transitions from moving
     * the domain timestamp backwards.
     */
    private void validateTransitionTime(Instant now) {

        Objects.requireNonNull(now, "Transition time is required");

        if (now.isBefore(updatedAt)) {

            throw new IllegalArgumentException("Transition time cannot precede updated time");
        }
    }

    private static String requireText(String value, String message) {

        if (value == null || value.isBlank()) {

            throw new IllegalArgumentException(message);
        }

        return value;
    }

    // ================================================
    // GETTERS - NO PUBLIC SETTERS
    // ================================================

    public UUID getId() {
        return id;
    }

    public UUID getOrderId() {
        return orderId;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public String getCurrency() {
        return currency;
    }

    public PaymentStatus getStatus() {
        return status;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public String getGatewayTransactionId() {
        return gatewayTransactionId;
    }

    public String getFailureReason() {
        return failureReason;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public Long getVersion() {
        return version;
    }
}
