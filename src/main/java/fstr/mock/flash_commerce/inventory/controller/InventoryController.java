package fstr.mock.flash_commerce.inventory.controller;

import fstr.mock.flash_commerce.inventory.dto.*;
import fstr.mock.flash_commerce.inventory.service.InventoryService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import jakarta.validation.Valid;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/inventories")
@Tag(
        name = "Inventory",
        description = "Inventory and stock management APIs"
)
public class InventoryController {

    private final InventoryService inventoryService;

    public InventoryController(
            InventoryService inventoryService
    ) {
        this.inventoryService = inventoryService;
    }

    @Operation(summary = "Create inventory for a product")
    @PostMapping
    public ResponseEntity<InventoryResponse> create(
            @Valid @RequestBody CreateInventoryRequest request
    ) {
        InventoryResponse response =
                inventoryService.create(request);

        return ResponseEntity
                .created(URI.create(
                        "/api/v1/inventories/" + response.id()
                ))
                .body(response);
    }

    @Operation(summary = "Get inventory by ID")
    @GetMapping("/{id}")
    public InventoryResponse getById(
            @PathVariable UUID id
    ) {
        return inventoryService.getById(id);
    }

    @Operation(summary = "Get inventory by product ID")
    @GetMapping("/products/{productId}")
    public InventoryResponse getByProductId(
            @PathVariable UUID productId
    ) {
        return inventoryService.getByProductId(productId);
    }

    @Operation(summary = "Add stock to inventory")
    @PostMapping("/products/{productId}/restock")
    public InventoryResponse restock(
            @PathVariable UUID productId,
            @Valid @RequestBody StockRequest request
    ) {
        return inventoryService.restock(
                productId,
                request.quantity()
        );
    }

    @Operation(summary = "Reserve stock")
    @PostMapping("/products/{productId}/reserve")
    public InventoryResponse reserve(
            @PathVariable UUID productId,
            @Valid @RequestBody StockRequest request
    ) {
        return inventoryService.reserve(
                productId,
                request.quantity()
        );
    }

    @Operation(summary = "Release reserved stock")
    @PostMapping("/products/{productId}/release")
    public InventoryResponse release(
            @PathVariable UUID productId,
            @Valid @RequestBody StockRequest request
    ) {
        return inventoryService.release(
                productId,
                request.quantity()
        );
    }

    @Operation(summary = "Confirm reserved stock")
    @PostMapping("/products/{productId}/confirm")
    public InventoryResponse confirm(
            @PathVariable UUID productId,
            @Valid @RequestBody StockRequest request
    ) {
        return inventoryService.confirm(
                productId,
                request.quantity()
        );
    }
}