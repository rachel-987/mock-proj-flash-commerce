package fstr.mock.flash_commerce.flashsale.controller;

import fstr.mock.flash_commerce.flashsale.dto.CreateFlashSaleRequest;
import fstr.mock.flash_commerce.flashsale.dto.FlashSaleResponse;
import fstr.mock.flash_commerce.flashsale.service.FlashSaleService;

import fstr.mock.flash_commerce.shared.pagination.PageQuery;
import fstr.mock.flash_commerce.shared.pagination.PageResult;

import io.swagger.v3.oas.annotations.tags.Tag;

import jakarta.validation.Valid;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/flash-sales")
@Tag(name = "Flash Sale")
public class FlashSaleController {

    private final FlashSaleService service;

    public FlashSaleController(
            FlashSaleService service
    ) {
        this.service = service;
    }

    @PostMapping
    public ResponseEntity<FlashSaleResponse> create(
            @Valid @RequestBody CreateFlashSaleRequest request
    ) {
        FlashSaleResponse response =
                service.create(request);

        URI location = URI.create(
                "/api/v1/flash-sales/" + response.id()
        );

        return ResponseEntity.created(location)
                .body(response);
    }

    @GetMapping("/{id}")
    public FlashSaleResponse getById(
            @PathVariable UUID id
    ) {
        return service.getById(id);
    }

    @GetMapping
    public PageResult<FlashSaleResponse> findAll(

            @RequestParam(defaultValue = "0")
            int page,

            @RequestParam(defaultValue = "20")
            int size
    ) {
        return service.findAll(
                new PageQuery(page, size)
        );
    }

    @PatchMapping("/{id}/publish")
    public FlashSaleResponse publish(
            @PathVariable UUID id
    ) {
        return service.publish(id);
    }

    @PatchMapping("/{id}/cancel")
    public FlashSaleResponse cancel(
            @PathVariable UUID id
    ) {
        return service.cancel(id);
    }

    @PatchMapping("/{id}/end")
    public FlashSaleResponse end(
            @PathVariable UUID id
    ) {
        return service.end(id);
    }
}