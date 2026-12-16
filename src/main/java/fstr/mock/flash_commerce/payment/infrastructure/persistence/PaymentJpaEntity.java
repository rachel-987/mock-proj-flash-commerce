
package fstr.mock.flash_commerce.payment.infrastructure.persistence;

import fstr.mock.flash_commerce.payment.domain.model.PaymentStatus;

import jakarta.persistence.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * JPA representation of the Payment aggregate.
 *
 * This entity belongs to the persistence layer.
 * Business behavior remains in Payment domain model.
 */
@Entity
@Table(
        name = "payments",
        uniqueConstraints = {
                @UniqueConstraint(
                        name = "uk_payments_order_id",
                        columnNames = "order_id"
                ),
                @UniqueConstraint(
                        name = "uk_payments_idempotency_key",
                        columnNames = "idempotency_key"
                ),
                @UniqueConstraint(
                        name = "uk_payments_gateway_transaction_id",
                        columnNames = "gateway_transaction_id"
                )
        }
)
public class PaymentJpaEntity {

    @Id
    @Column(
            name = "id",
            nullable = false,
            updatable = false
    )
    private UUID id;

    @Column(
            name = "order_id",
            nullable = false,
            updatable = false
    )
    private UUID orderId;

    @Column(
            name = "amount",
            nullable = false,
            precision = 19,
            scale = 2,
            updatable = false
    )
    private BigDecimal amount;

    @Column(
            name = "currency",
            nullable = false,
            length = 3,
            updatable = false
    )
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(
            name = "status",
            nullable = false,
            length = 20
    )
    private PaymentStatus status;

    @Column(
            name = "idempotency_key",
            nullable = false,
            length = 128,
            updatable = false
    )
    private String idempotencyKey;

    @Column(
            name = "gateway_transaction_id",
            length = 128
    )
    private String gatewayTransactionId;

    @Column(
            name = "failure_reason",
            length = 500
    )
    private String failureReason;

    @Column(
            name = "created_at",
            nullable = false,
            updatable = false
    )
    private Instant createdAt;

    @Column(
            name = "updated_at",
            nullable = false
    )
    private Instant updatedAt;

    /**
     * Hibernate-managed optimistic locking version.
     *
     * Null identifies a newly created entity.
     */
    @Version
    @Column(
            name = "version",
            nullable = false
    )
    private Long version;

    /**
     * Required by JPA.
     */
    protected PaymentJpaEntity() {
    }

    /**
     * Used by the persistence mapper.
     */
    public PaymentJpaEntity(
            UUID id,
            UUID orderId,
            BigDecimal amount,
            String currency,
            PaymentStatus status,
            String idempotencyKey,
            String gatewayTransactionId,
            String failureReason,
            Instant createdAt,
            Instant updatedAt,
            Long version
    ) {

        this.id = id;
        this.orderId = orderId;
        this.amount = amount;
        this.currency = currency;
        this.status = status;
        this.idempotencyKey = idempotencyKey;
        this.gatewayTransactionId = gatewayTransactionId;
        this.failureReason = failureReason;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
        this.version = version;
    }

    // ================================================
    // GETTERS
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
