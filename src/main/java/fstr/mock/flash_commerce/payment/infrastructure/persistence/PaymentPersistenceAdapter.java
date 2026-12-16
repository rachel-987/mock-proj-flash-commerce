package fstr.mock.flash_commerce.payment.infrastructure.persistence;

import fstr.mock.flash_commerce.payment.domain.model.Payment;
import fstr.mock.flash_commerce.payment.application.port.out.PaymentRepository;

import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

/**
 * PostgreSQL/JPA implementation of PaymentRepository.
 * <p>
 * Connects the domain persistence port to
 * Spring Data JPA infrastructure.
 */
@Repository
public class PaymentPersistenceAdapter implements PaymentRepository {

    private final PaymentJpaRepository jpaRepository;

    public PaymentPersistenceAdapter(PaymentJpaRepository jpaRepository) {

        this.jpaRepository = jpaRepository;
    }

    /**
     * Persist payment and return the latest
     * aggregate state with its updated version.
     */
    @Override
    public Payment save(Payment payment) {

        PaymentJpaEntity entity = PaymentPersistenceMapper.toEntity(payment);

        // Flush SQL immediately so that database
        // constraint violations and optimistic
        // locking conflicts are detected early.
        PaymentJpaEntity saved = jpaRepository.saveAndFlush(entity);

        return PaymentPersistenceMapper.toDomain(saved);
    }

    @Override
    public Optional<Payment> findById(UUID id) {

        return jpaRepository.findById(id).map(PaymentPersistenceMapper::toDomain);
    }

    @Override
    public Optional<Payment> findByOrderId(UUID orderId) {

        return jpaRepository.findByOrderId(orderId).map(PaymentPersistenceMapper::toDomain);
    }

    @Override
    public Optional<Payment> findByIdempotencyKey(String idempotencyKey) {

        return jpaRepository.findByIdempotencyKey(idempotencyKey).map(PaymentPersistenceMapper::toDomain);
    }

    @Override
    public Optional<Payment> findByGatewayTransactionId(String gatewayTransactionId) {

        return jpaRepository.findByGatewayTransactionId(gatewayTransactionId).map(PaymentPersistenceMapper::toDomain);
    }
}
