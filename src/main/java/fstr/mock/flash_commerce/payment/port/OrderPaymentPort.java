package fstr.mock.flash_commerce.payment.port;

import java.util.Optional;
import java.util.UUID;

/**
 * Output port for obtaining trusted order information.
 * <p>
 * The payment module does not depend directly on
 * OrderService, OrderRepository or OrderJpaEntity.
 */
public interface OrderPaymentPort {

    Optional<OrderPaymentSnapshot> findByOrderId(UUID orderId);
}