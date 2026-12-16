package fstr.mock.flash_commerce.payment.infrastructure.web;

import fstr.mock.flash_commerce.payment.application.dto.CreatePaymentRequest;
import fstr.mock.flash_commerce.payment.application.dto.PaymentResponse;
import fstr.mock.flash_commerce.payment.domain.model.PaymentStatus;
import fstr.mock.flash_commerce.payment.application.service.PaymentService;

import io.swagger.v3.oas.annotations.tags.Tag;

import jakarta.validation.Valid;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import org.springframework.http.ResponseEntity;

import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/payments")
@Tag(name = "Payment")
@ConditionalOnProperty(name = "app.payment.processing.enabled", havingValue = "true")
public class PaymentController {

    private final PaymentService paymentService;

    public PaymentController(PaymentService paymentService) {
        this.paymentService = paymentService;
    }

    /**
     * Starts or returns the existing payment
     * associated with an order.
     */
    @PostMapping
    public ResponseEntity<PaymentResponse> pay(@Valid @RequestBody CreatePaymentRequest request) {
        PaymentResponse response = paymentService.pay(request.orderId());
        return toOperationResponse(response);
    }

    /**
     * Retrieves the current payment state.
     */
    @GetMapping("/{id}")
    public PaymentResponse getById(@PathVariable UUID id) {
        return paymentService.getById(id);
    }

    /**
     * Retrieves the payment associated with an order.
     */
    @GetMapping("/orders/{orderId}")
    public PaymentResponse getByOrderId(@PathVariable UUID orderId) {
        return paymentService.getByOrderId(orderId);
    }

    /**
     * Queries the gateway without creating
     * an additional charge.
     * <p>
     * Intended for internal or administrative use.
     */
    @PostMapping("/{id}/reconcile")
    public ResponseEntity<PaymentResponse> reconcile(@PathVariable UUID id) {

        PaymentResponse response = paymentService.reconcile(id);

        return toOperationResponse(response);
    }

    private ResponseEntity<PaymentResponse> toOperationResponse(PaymentResponse response) {

        URI location = URI.create("/api/v1/payments/" + response.id());

        if (response.status() == PaymentStatus.PROCESSING || response.status() == PaymentStatus.UNKNOWN || response.status() == PaymentStatus.PENDING) {

            return ResponseEntity.accepted().location(location).body(response);
        }

        return ResponseEntity.ok().location(location).body(response);
    }
}
