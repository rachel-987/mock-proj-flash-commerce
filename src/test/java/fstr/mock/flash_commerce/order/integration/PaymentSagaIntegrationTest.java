package fstr.mock.flash_commerce.order.integration;

import fstr.mock.flash_commerce.catalog.application.dto.CreateProductRequest;
import fstr.mock.flash_commerce.catalog.application.service.ProductService;
import fstr.mock.flash_commerce.flashsale.application.dto.CreateFlashSaleRequest;
import fstr.mock.flash_commerce.flashsale.application.service.FlashSaleService;
import fstr.mock.flash_commerce.inventory.application.dto.CreateInventoryRequest;
import fstr.mock.flash_commerce.inventory.application.service.InventoryService;
import fstr.mock.flash_commerce.order.application.dto.CreateOrderRequest;
import fstr.mock.flash_commerce.order.domain.model.Order;
import fstr.mock.flash_commerce.order.application.service.OrderService;
import fstr.mock.flash_commerce.payment.application.port.out.PaymentGateway;
import fstr.mock.flash_commerce.payment.application.port.out.PaymentGatewayResult;
import fstr.mock.flash_commerce.payment.domain.model.PaymentStatus;
import fstr.mock.flash_commerce.payment.application.service.PaymentService;
import fstr.mock.flash_commerce.shared.MutableClock;
import fstr.mock.flash_commerce.shared.messaging.application.event.PublishReceipt;
import fstr.mock.flash_commerce.shared.messaging.outbox.domain.model.OutboxEvent;
import fstr.mock.flash_commerce.shared.messaging.outbox.domain.model.OutboxStatus;
import fstr.mock.flash_commerce.shared.messaging.outbox.application.port.out.OutboxRepository;
import fstr.mock.flash_commerce.shared.messaging.outbox.application.service.OutboxPublisherService;
import fstr.mock.flash_commerce.shared.messaging.application.port.out.RawEventPublisher;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.GroupIdNotFoundException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * Minimal checkout choreography: real PostgreSQL, Outbox, Kafka producer,
 * Kafka listener and committed consumer offsets. Only the external payment
 * gateway is mocked. The scheduler is disabled to expose the consistency gap
 * deterministically before manually invoking the real outbox publisher.
 */
@SpringBootTest(properties = {
        "app.saga.enabled=true",
        "app.saga.group-id=flashcommerce.test.order-saga.v1",
        "app.saga.listener-auto-startup=true",
        "app.payment.processing.enabled=true",
        "app.messaging.kafka.enabled=true",
        "app.messaging.kafka.lab.enabled=false",
        "app.messaging.kafka.topics.payment-events=flashcommerce.test.saga.payment.v1",
        "app.messaging.outbox.enabled=false",
        "app.scheduling.enabled=false",
        "app.cache.product.invalidation.enabled=false",
        "app.order.payment-timeout=15m",
        "spring.kafka.consumer.enable-auto-commit=false",
        "spring.kafka.consumer.auto-offset-reset=earliest",
        "spring.kafka.listener.ack-mode=manual_immediate",
        "spring.kafka.listener.auto-startup=false",
        "spring.jpa.show-sql=false",
        "logging.level.org.hibernate.SQL=OFF"
})
@EmbeddedKafka(partitions = 3,
        topics = {PaymentSagaIntegrationTest.TOPIC, PaymentSagaIntegrationTest.TOPIC + ".DLT"},
        bootstrapServersProperty = "spring.kafka.bootstrap-servers")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import(PaymentSagaIntegrationTest.ClockConfig.class)
class PaymentSagaIntegrationTest {
    static final String TOPIC = "flashcommerce.test.saga.payment.v1";
    private static final String GROUP = "flashcommerce.test.order-saga.v1";
    private static final Instant NOW = Instant.parse("2026-12-20T04:00:00Z");
    private static final Instant START = NOW.plusSeconds(3600);
    private static final BigDecimal PRICE = new BigDecimal("12000000");

    @Autowired private ProductService productService;
    @Autowired private InventoryService inventoryService;
    @Autowired private FlashSaleService flashSaleService;
    @Autowired private OrderService orderService;
    @Autowired private PaymentService paymentService;
    @Autowired private OutboxPublisherService publisherService;
    @Autowired private OutboxRepository outboxRepository;
    @Autowired private RawEventPublisher rawPublisher;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private MutableClock clock;
    @Autowired private EmbeddedKafkaBroker broker;
    @MockitoBean private PaymentGateway gateway;

    private final List<UUID> orderIds = new ArrayList<>();
    private Admin admin;

    @TestConfiguration
    static class ClockConfig {
        @Bean @Primary
        MutableClock testClock() {
            return new MutableClock(NOW, ZoneOffset.UTC);
        }
    }

    @BeforeEach
    void setUp() {
        clock.setInstant(NOW);
        admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG,
                broker.getBrokersAsString()));
        // A dedicated broker topic prevents consumption of old business events.
        // Do not delete unrelated rows from the shared local database.
    }

    @AfterEach
    void tearDown() {
        try {
            if (admin != null) admin.close(Duration.ofSeconds(5));
        } finally {
            for (UUID orderId : orderIds) {
                jdbcTemplate.update("DELETE FROM outbox_events WHERE destination = ? AND aggregate_id = ?",
                        TOPIC, orderId.toString());
            }
        }
    }

    private record Fixture(UUID productId, UUID saleId, UUID orderId) { }

    private Fixture createOrder() {
        clock.setInstant(NOW);
        var product = productService.create(new CreateProductRequest(
                "SAGA-" + UUID.randomUUID(), "Saga test product", "Saga integration fixture",
                new BigDecimal("18000000")));
        inventoryService.create(new CreateInventoryRequest(product.id(), 100L));
        var sale = flashSaleService.create(new CreateFlashSaleRequest(
                product.id(), "Saga test sale", PRICE, 50L, 1L, START, START.plusSeconds(3600)));
        flashSaleService.publish(sale.id());
        clock.setInstant(START.plusSeconds(60));
        var order = orderService.create(new CreateOrderRequest(
                UUID.randomUUID(), sale.id(), 1L), UUID.randomUUID().toString());
        orderIds.add(order.id());
        assertEquals(Order.Status.PENDING_PAYMENT, order.status());
        return new Fixture(product.id(), sale.id(), order.id());
    }

    private List<UUID> outboxIds(UUID orderId) {
        return jdbcTemplate.query("""
                SELECT id FROM outbox_events
                WHERE destination = ? AND aggregate_id = ?
                """, (rs, row) -> rs.getObject("id", UUID.class), TOPIC, orderId.toString());
    }

    private OutboxEvent singleEvent(UUID orderId, String type) {
        var ids = outboxIds(orderId);
        assertEquals(1, ids.size());
        var event = outboxRepository.findById(ids.getFirst()).orElseThrow();
        assertEquals(type, event.getEventType());
        return event;
    }

    private void assertBusinessState(Fixture f, Order.Status orderStatus,
                                     long stock, long reserved, long sold) {
        var order = orderService.getById(f.orderId());
        var inventory = inventoryService.getByProductId(f.productId());
        var sale = flashSaleService.getById(f.saleId());
        assertAll(
                () -> assertEquals(orderStatus, order.status()),
                () -> assertEquals(stock, inventory.totalStock()),
                () -> assertEquals(reserved, inventory.reservedStock()),
                () -> assertEquals(stock - reserved, inventory.availableStock()),
                () -> assertEquals(reserved, sale.reservedQuantity()),
                () -> assertEquals(sold, sale.soldQuantity()),
                () -> assertEquals(50L - reserved - sold, sale.availableQuantity()));
    }

    private void awaitCondition(BooleanSupplier condition, String description) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(50);
        }
        fail("Timed out waiting for " + description);
    }

    private void publishAndAwait(OutboxEvent event, Fixture f, Order.Status expected) throws Exception {
        assertEquals(OutboxStatus.PENDING, event.getStatus());
        assertTrue(publisherService.publishNext());
        assertEquals(OutboxStatus.PUBLISHED,
                outboxRepository.findById(event.getId()).orElseThrow().getStatus());
        awaitCondition(() -> orderService.getById(f.orderId()).status() == expected,
                "order status " + expected);
    }

    /** Wait for committed Kafka offset, not merely the producer ACK. */
    private void awaitCommitted(PublishReceipt receipt) throws Exception {
        TopicPartition partition = new TopicPartition(receipt.destination(), receipt.partition());
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (System.nanoTime() < deadline) {
            try {
                var offsets = admin.listConsumerGroupOffsets(GROUP)
                        .partitionsToOffsetAndMetadata().get(5, TimeUnit.SECONDS);
                var committed = offsets.get(partition);
                if (committed != null && committed.offset() >= receipt.offset() + 1) return;
            } catch (ExecutionException ex) {
                if (!(ex.getCause() instanceof GroupIdNotFoundException)) throw ex;
            }
            Thread.sleep(50);
        }
        fail("Saga consumer did not commit duplicate record offset " + receipt.offset());
    }

    private void deliverDuplicate(OutboxEvent event) throws Exception {
        // Resend the exact stored payload and key. The same partition receives
        // the duplicate after the original. No test-only business dedup cache.
        var receipt = rawPublisher.publish(event.getDestination(), event.getMessageKey(), event.getPayload())
                .toCompletableFuture().get(40, TimeUnit.SECONDS);
        awaitCommitted(receipt);
    }

    @Test
    void successfulPaymentEventuallyConfirmsOrderAndIgnoresDuplicate() throws Exception {
        var f = createOrder();
        when(gateway.charge(any())).thenReturn(PaymentGatewayResult.succeeded("GW-" + UUID.randomUUID()));
        var payment = paymentService.pay(f.orderId());
        assertEquals(PaymentStatus.SUCCEEDED, payment.status());
        // TX2 committed, but downstream consumer has not yet received the event.
        assertBusinessState(f, Order.Status.PAYMENT_PROCESSING, 100, 1, 0);
        var event = singleEvent(f.orderId(), "PaymentSucceeded");
        publishAndAwait(event, f, Order.Status.PAID);
        deliverDuplicate(event);
        assertBusinessState(f, Order.Status.PAID, 99, 0, 1);
        verify(gateway, times(1)).charge(any());
        assertEquals(1, outboxIds(f.orderId()).size());
        System.out.println("SAGA SUCCESS: PAYMENT_PROCESSING -> PAID; duplicate acknowledged; stock=99; sold=1");
    }

    @Test
    void declinedPaymentCompensatesReservationAndIgnoresDuplicate() throws Exception {
        var f = createOrder();
        when(gateway.charge(any())).thenReturn(PaymentGatewayResult.failed("INSUFFICIENT_FUNDS"));
        var payment = paymentService.pay(f.orderId());
        assertEquals(PaymentStatus.FAILED, payment.status());
        assertBusinessState(f, Order.Status.PAYMENT_PROCESSING, 100, 1, 0);
        var event = singleEvent(f.orderId(), "PaymentFailed");
        publishAndAwait(event, f, Order.Status.CANCELLED);
        deliverDuplicate(event);
        assertBusinessState(f, Order.Status.CANCELLED, 100, 0, 0);
        verify(gateway, times(1)).charge(any());
        assertEquals(1, outboxIds(f.orderId()).size());
        System.out.println("SAGA COMPENSATION: PAYMENT_PROCESSING -> CANCELLED; duplicate acknowledged; stock=100; reserved=0");
    }

    @Test
    void unknownPaymentRetainsReservationUntilReconciliation() throws Exception {
        var f = createOrder();
        when(gateway.charge(any())).thenReturn(PaymentGatewayResult.unknown("GATEWAY_TIMEOUT"));
        var payment = paymentService.pay(f.orderId());
        assertEquals(PaymentStatus.UNKNOWN, payment.status());
        assertTrue(outboxIds(f.orderId()).isEmpty());
        assertBusinessState(f, Order.Status.PAYMENT_PROCESSING, 100, 1, 0);
        when(gateway.findByIdempotencyKey(anyString()))
                .thenReturn(PaymentGatewayResult.succeeded("GW-" + UUID.randomUUID()));
        var recovered = paymentService.reconcile(payment.id());
        assertEquals(PaymentStatus.SUCCEEDED, recovered.status());
        assertBusinessState(f, Order.Status.PAYMENT_PROCESSING, 100, 1, 0);
        var event = singleEvent(f.orderId(), "PaymentSucceeded");
        publishAndAwait(event, f, Order.Status.PAID);
        // Also wait for a duplicate's committed offset so the final assertion
        // cannot race a listener transaction still processing the record.
        deliverDuplicate(event);
        assertBusinessState(f, Order.Status.PAID, 99, 0, 1);
        verify(gateway, times(1)).charge(any());
        verify(gateway, times(1)).findByIdempotencyKey(anyString());
        System.out.println("SAGA RECONCILIATION: UNKNOWN -> SUCCEEDED -> PAID; charge=1; lookup=1");
    }
}
