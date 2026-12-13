package fstr.mock.flash_commerce.order.scheduler;

import fstr.mock.flash_commerce.order.service.OrderService;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

@Component
public class OrderExpirationScheduler {

    private static final Logger log =
            LoggerFactory.getLogger(
                    OrderExpirationScheduler.class
            );

    private final OrderService orderService;

    private final int batchSize;

    public OrderExpirationScheduler(
            OrderService orderService,

            @Value("${app.order.expiration.batch-size:100}")
            int batchSize
    ) {

        this.orderService = orderService;
        this.batchSize = batchSize;
    }

    @Scheduled(
            fixedDelayString =
                    "${app.order.expiration.fixed-delay-ms:30000}"
    )
    public void expireOrders() {

        List<UUID> orderIds =
                orderService.findExpiredOrderIds(batchSize);

        if (orderIds.isEmpty()) {
            return;
        }

        int expired = 0;
        int skipped = 0;
        int failed = 0;

        for (UUID orderId : orderIds) {

            try {

                boolean success =
                        orderService.expire(orderId);

                if (success) {
                    expired++;
                } else {
                    skipped++;
                }

            } catch (Exception ex) {

                failed++;

                log.error(
                        "Failed to expire order: {}",
                        orderId,
                        ex
                );
            }
        }

        log.info(
                "Order expiration completed: " +
                        "scanned={}, expired={}, skipped={}, failed={}",
                orderIds.size(),
                expired,
                skipped,
                failed
        );
    }
}