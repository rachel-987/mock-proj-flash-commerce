package fstr.mock.flash_commerce.order.persistence;

import fstr.mock.flash_commerce.order.model.Order;
import fstr.mock.flash_commerce.order.repository.OrderRepository;

import fstr.mock.flash_commerce.shared.pagination.PageQuery;
import fstr.mock.flash_commerce.shared.pagination.PageResult;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Repository;

import org.springframework.dao.DataIntegrityViolationException;

import org.hibernate.exception.ConstraintViolationException;
import fstr.mock.flash_commerce.order.repository
        .DuplicateOrderKeyException;

import org.springframework.dao.DataIntegrityViolationException;

import org.hibernate.exception.ConstraintViolationException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class OrderPersistenceAdapter
        implements OrderRepository {

    private final OrderJpaRepository jpaRepository;

    public OrderPersistenceAdapter(
            OrderJpaRepository jpaRepository
    ) {
        this.jpaRepository = jpaRepository;
    }

    @Override
    public Optional<Order> findById(UUID id) {

        return jpaRepository.findById(id)
                .map(OrderJpaEntity::toDomain);
    }

    @Override
    public Optional<Order> findByIdForUpdate(UUID id) {

        return jpaRepository.findByIdForUpdate(id)
                .map(OrderJpaEntity::toDomain);
    }

    @Override
    public Optional<Order>
    findByCustomerIdAndIdempotencyKey(
            UUID customerId,
            String idempotencyKey
    ) {

        return jpaRepository
                .findByCustomerIdAndIdempotencyKey(
                        customerId,
                        idempotencyKey
                )
                .map(OrderJpaEntity::toDomain);
    }

    @Override
    public PageResult<Order> findAll(PageQuery query) {

        Page<OrderJpaEntity> page =
                jpaRepository.findAll(
                        createPageRequest(query)
                );

        return toPageResult(page);
    }

    @Override
    public PageResult<Order> findByCustomerId(
            UUID customerId,
            PageQuery query
    ) {

        Page<OrderJpaEntity> page =
                jpaRepository.findByCustomerId(
                        customerId,
                        createPageRequest(query)
                );

        return toPageResult(page);
    }

    @Override
    public long sumPurchasedQuantity(
            UUID customerId,
            UUID flashSaleId
    ) {

        return jpaRepository.sumPurchasedQuantity(
                customerId,
                flashSaleId,
                List.of(
                        Order.Status.PENDING_PAYMENT,
                        Order.Status.PAID
                )
        );
    }

    @Override
    public List<UUID> findExpiredOrderIds(
            Instant now,
            int limit
    ) {

        return jpaRepository.findExpiredOrderIds(
                Order.Status.PENDING_PAYMENT,
                now,
                PageRequest.of(0, limit)
        );
    }

    @Override
    public Order save(Order order) {

        OrderJpaEntity entity =
                OrderJpaEntity.from(order);

        try {

            return jpaRepository.saveAndFlush(entity)
                    .toDomain();

        } catch (DataIntegrityViolationException ex) {

            if (isDuplicateIdempotencyKey(ex)) {
                throw new DuplicateOrderKeyException(ex);
            }

            throw ex;
        }
    }

    private PageRequest createPageRequest(
            PageQuery query
    ) {

        return PageRequest.of(
                query.page(),
                query.size(),
                Sort.by(
                        Sort.Order.desc("createdAt"),
                        Sort.Order.desc("id")
                )
        );
    }

    private PageResult<Order> toPageResult(
            Page<OrderJpaEntity> page
    ) {

        Page<Order> domainPage =
                page.map(OrderJpaEntity::toDomain);

        return new PageResult<>(
                domainPage.getContent(),
                domainPage.getNumber(),
                domainPage.getSize(),
                domainPage.getTotalElements(),
                domainPage.getTotalPages()
        );
    }

    private boolean isDuplicateIdempotencyKey(
            Throwable exception
    ) {
        Throwable cause = exception;

        while (cause != null) {

            if (cause instanceof ConstraintViolationException ex) {

                if ("uk_orders_customer_idempotency"
                        .equalsIgnoreCase(ex.getConstraintName())) {

                    return true;
                }
            }

            cause = cause.getCause();
        }

        return false;
    }
}