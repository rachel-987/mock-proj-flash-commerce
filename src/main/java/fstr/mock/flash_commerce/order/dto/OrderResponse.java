package fstr.mock.flash_commerce.order.dto;

import fstr.mock.flash_commerce.order.model.Order;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record OrderResponse(

        UUID id,

        UUID customerId,
        UUID flashSaleId,
        UUID productId,

        String idempotencyKey,

        long quantity,

        BigDecimal unitPrice,
        BigDecimal totalAmount,

        Order.Status status,

        Instant expiresAt,
        Instant paidAt,

        boolean expired,
        boolean canPay,

        Instant createdAt,
        Instant updatedAt

) {

    public static OrderResponse from(
            Order order,
            Instant now
    ) {

        return new OrderResponse(
                order.getId(),

                order.getCustomerId(),
                order.getFlashSaleId(),
                order.getProductId(),

                order.getIdempotencyKey(),

                order.getQuantity(),

                order.getUnitPrice().amount(),
                order.getTotalAmount().amount(),

                order.getStatus(),

                order.getExpiresAt(),
                order.getPaidAt(),

                order.isExpired(now),
                order.canPay(now),

                order.getCreatedAt(),
                order.getUpdatedAt()
        );
    }
}