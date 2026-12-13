package fstr.mock.flash_commerce.order.controller;

import fstr.mock.flash_commerce.order.dto.CreateOrderRequest;
import fstr.mock.flash_commerce.order.dto.OrderResponse;
import fstr.mock.flash_commerce.order.service.OrderService;

import fstr.mock.flash_commerce.shared.pagination.PageQuery;
import fstr.mock.flash_commerce.shared.pagination.PageResult;

import io.swagger.v3.oas.annotations.tags.Tag;

import jakarta.validation.Valid;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/orders")
@Tag(name = "Order")
public class OrderController {

    private final OrderService service;

    public OrderController(OrderService service) {
        this.service = service;
    }

    @PostMapping
    public ResponseEntity<OrderResponse> create(

            @RequestHeader("Idempotency-Key")
            String idempotencyKey,

            @Valid @RequestBody
            CreateOrderRequest request
    ) {

        OrderResponse response =
                service.create(
                        request,
                        idempotencyKey
                );

        URI location = URI.create(
                "/api/v1/orders/" + response.id()
        );

        return ResponseEntity.created(location)
                .body(response);
    }

    @GetMapping("/{id}")
    public OrderResponse getById(
            @PathVariable UUID id
    ) {

        return service.getById(id);
    }

    @GetMapping
    public PageResult<OrderResponse> findAll(

            @RequestParam(defaultValue = "0")
            int page,

            @RequestParam(defaultValue = "20")
            int size
    ) {

        return service.findAll(
                new PageQuery(page, size)
        );
    }

    @GetMapping("/customers/{customerId}")
    public PageResult<OrderResponse> findByCustomerId(

            @PathVariable UUID customerId,

            @RequestParam(defaultValue = "0")
            int page,

            @RequestParam(defaultValue = "20")
            int size
    ) {

        return service.findByCustomerId(
                customerId,
                new PageQuery(page, size)
        );
    }

    @PatchMapping("/{id}/cancel")
    public OrderResponse cancel(
            @PathVariable UUID id
    ) {

        return service.cancel(id);
    }
}