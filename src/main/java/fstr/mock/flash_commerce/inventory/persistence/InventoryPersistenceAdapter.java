package fstr.mock.flash_commerce.inventory.persistence;

import fstr.mock.flash_commerce.inventory.model.Inventory;
import fstr.mock.flash_commerce.inventory.repository.InventoryRepository;
import fstr.mock.flash_commerce.shared.exception.BusinessException;
import fstr.mock.flash_commerce.shared.exception.ErrorCode;

import org.hibernate.exception.ConstraintViolationException;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Repository
public class InventoryPersistenceAdapter
        implements InventoryRepository {

    private final InventoryJpaRepository jpaRepository;

    public InventoryPersistenceAdapter(
            InventoryJpaRepository jpaRepository
    ) {
        this.jpaRepository = jpaRepository;
    }

    @Override
    public boolean existsByProductId(UUID productId) {

        return jpaRepository.existsByProductId(productId);
    }

    @Override
    public Optional<Inventory> findById(UUID id) {

        return jpaRepository.findById(id)
                .map(InventoryJpaEntity::toDomain);
    }

    @Override
    public Optional<Inventory> findByProductId(UUID productId) {

        return jpaRepository.findByProductId(productId)
                .map(InventoryJpaEntity::toDomain);
    }

    @Override
    public Inventory save(Inventory inventory) {

        try {
            InventoryJpaEntity entity =
                    InventoryJpaEntity.from(inventory);

            return jpaRepository.saveAndFlush(entity)
                    .toDomain();

        } catch (DataIntegrityViolationException ex) {

            if (isDuplicateProductId(ex)) {
                throw new BusinessException(
                        ErrorCode.INVENTORY_ALREADY_EXISTS
                );
            }

            throw ex;
        }
    }

    private boolean isDuplicateProductId(Throwable ex) {

        Throwable cause = ex;

        while (cause != null) {

            if (cause instanceof ConstraintViolationException violation) {

                return "uk_inventories_product_id"
                        .equalsIgnoreCase(
                                violation.getConstraintName()
                        );
            }

            cause = cause.getCause();
        }

        return false;
    }

    @Override
    public Optional<Inventory> findByProductIdForUpdate(
            UUID productId
    ) {
        return jpaRepository
                .findByProductIdForUpdate(productId)
                .map(InventoryJpaEntity::toDomain);
    }

    @Override
    public boolean reserveStock(
            UUID productId,
            long quantity,
            Instant now
    ) {
        int affectedRows = jpaRepository.reserveStock(
                productId,
                quantity,
                now
        );

        return affectedRows == 1;
    }
}