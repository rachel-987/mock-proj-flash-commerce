package fstr.mock.flash_commerce.payment.infrastructure.order;

import fstr.mock.flash_commerce.order.dto.OrderResponse;
import fstr.mock.flash_commerce.order.service.OrderService;

import fstr.mock.flash_commerce.payment.port.OrderPaymentPort;
import fstr.mock.flash_commerce.payment.port.OrderPaymentSnapshot;

import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

/**
 * In-process adapter connecting the payment
 * and order modules in the modular monolith.
 * <p>
 * The payment application layer does not depend
 * directly on order implementation details.
 */
@Component
public class OrderPaymentAdapter implements OrderPaymentPort {

    private final OrderService orderService;

    public OrderPaymentAdapter(OrderService orderService) {

        this.orderService = orderService;
    }

    @Override
    public Optional<OrderPaymentSnapshot> findByOrderId(UUID orderId) {

        return orderService.findForPayment(orderId)

                .map(this::toSnapshot);
    }

    @Override
    public void claimForPayment(UUID orderId) {

        orderService.claimForPayment(orderId);
    }

    @Override
    public void completePayment(UUID orderId) {

        orderService.completePayment(orderId);
    }

    @Override
    public void failPayment(UUID orderId) {

        orderService.failPayment(orderId);
    }

    private OrderPaymentSnapshot toSnapshot(OrderResponse order) {

        return new OrderPaymentSnapshot(

                order.id(),

                order.totalAmount(),

                "VND",

                order.canPay());
    }
}
