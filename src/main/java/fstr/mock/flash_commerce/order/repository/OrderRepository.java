package fstr.mock.flash_commerce.order.repository;

import fstr.mock.flash_commerce.order.model.Order;
import fstr.mock.flash_commerce.shared.pagination.PageQuery;
import fstr.mock.flash_commerce.shared.pagination.PageResult;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OrderRepository {

    Optional<Order> findById(UUID id);

    Optional<Order> findByIdForUpdate(UUID id);

    Optional<Order> findByCustomerIdAndIdempotencyKey(
            UUID customerId,
            String idempotencyKey
    );

    PageResult<Order> findAll(PageQuery query);

    PageResult<Order> findByCustomerId(
            UUID customerId,
            PageQuery query
    );

    long sumPurchasedQuantity(
            UUID customerId,
            UUID flashSaleId
    );

    List<UUID> findExpiredOrderIds(
            Instant now,
            int limit
    );

    Order save(Order order);
}