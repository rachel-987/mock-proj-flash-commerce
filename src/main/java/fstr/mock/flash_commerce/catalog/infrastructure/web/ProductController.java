package fstr.mock.flash_commerce.catalog.infrastructure.web;

import fstr.mock.flash_commerce.catalog.application.dto.CreateProductRequest;
import fstr.mock.flash_commerce.catalog.application.dto.ProductResponse;
import fstr.mock.flash_commerce.catalog.application.dto.UpdateProductRequest;
import fstr.mock.flash_commerce.catalog.application.service.ProductQueryService;
import fstr.mock.flash_commerce.catalog.application.service.ProductService;
import fstr.mock.flash_commerce.shared.application.pagination.PageQuery;
import fstr.mock.flash_commerce.shared.application.pagination.PageResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/products")
@Tag(
        name = "Catalog",
        description = "Product management APIs"
)
public class ProductController {

    private final ProductService productService;
    private final ProductQueryService queryService;

    public ProductController(
            ProductService productService, ProductQueryService queryService
    ) {
        this.productService = productService;
        this.queryService = queryService;
    }

    @Operation(summary = "Create a new product")
    @PostMapping    public ResponseEntity<ProductResponse> create(
            @Valid @RequestBody CreateProductRequest request
    ) {
        ProductResponse response =
                productService.create(request);

        return ResponseEntity
                .created(URI.create(
                        "/api/v1/products/" + response.id()
                ))
                .body(response);
    }

    @Operation(summary = "Get product by ID")
    @GetMapping("/{id}")
    public ProductResponse getById(
            @PathVariable UUID id
    ) {

        return queryService.getById(id);
    }

    @Operation(summary = "Get products with pagination")
    @GetMapping
    public PageResult<ProductResponse> findAll(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return productService.findAll(
                new PageQuery(page, size)
        );
    }

    @Operation(summary = "Update product")
    @PutMapping("/{id}")
    public ProductResponse update(
            @PathVariable UUID id,
            @Valid @RequestBody UpdateProductRequest request
    ) {
        return productService.update(id, request);
    }

    @Operation(summary = "Activate product")
    @PatchMapping("/{id}/activate")
    public ProductResponse activate(
            @PathVariable UUID id
    ) {
        return productService.activate(id);
    }

    @Operation(summary = "Deactivate product")
    @PatchMapping("/{id}/deactivate")
    public ProductResponse deactivate(
            @PathVariable UUID id
    ) {
        return productService.deactivate(id);
    }
}