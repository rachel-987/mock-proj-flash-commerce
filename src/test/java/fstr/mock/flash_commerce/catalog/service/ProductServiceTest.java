package fstr.mock.flash_commerce.catalog.service;


import fstr.mock.flash_commerce.catalog.dto.*;
import fstr.mock.flash_commerce.catalog.model.*;
import fstr.mock.flash_commerce.catalog.repository.ProductRepository;
import fstr.mock.flash_commerce.shared.exception.*;
import fstr.mock.flash_commerce.shared.model.Money;
import fstr.mock.flash_commerce.shared.pagination.*;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import org.springframework.context.ApplicationEventPublisher;

@ExtendWith(MockitoExtension.class)
class ProductServiceTest {

    @Mock
    private ProductRepository repository;

    private ProductService productService;

    private static final Instant NOW =
            Instant.parse("2026-01-01T00:00:00Z");

    @Mock
    private ApplicationEventPublisher eventPublisher;

    @BeforeEach
    void setUp() {

        Clock clock = Clock.fixed(
                NOW,
                ZoneOffset.UTC
        );

        productService = new ProductService(
                repository,
                clock,
                eventPublisher
        );
    }

    private CreateProductRequest createRequest() {

        return new CreateProductRequest(
                "IP001",
                "iPhone 16",
                "128GB Black",
                new BigDecimal("20000000")
        );
    }

    private Product createProduct() {

        return Product.create(
                Sku.of("IP001"),
                "iPhone 16",
                "128GB Black",
                Money.of(new BigDecimal("20000000")),
                NOW.minusSeconds(60)
        );
    }

    @Test
    void shouldCreateProductSuccessfully() {

        // Arrange
        CreateProductRequest request = createRequest();

        when(repository.existsBySku(Sku.of("IP001")))
                .thenReturn(false);

        when(repository.save(any(Product.class)))
                .thenAnswer(invocation ->
                        invocation.getArgument(0)
                );

        // Act
        ProductResponse response =
                productService.create(request);

        // Assert
        assertNotNull(response.id());
        assertEquals("IP001", response.sku());
        assertEquals("iPhone 16", response.name());
        assertEquals(NOW, response.createdAt());

        assertEquals(
                Product.Status.ACTIVE,
                response.status()
        );

        verify(repository)
                .existsBySku(Sku.of("IP001"));

        verify(repository)
                .save(any(Product.class));
    }

    @Test
    void shouldRejectDuplicateSku() {

        when(repository.existsBySku(Sku.of("IP001")))
                .thenReturn(true);

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> productService.create(createRequest())
        );

        assertEquals(
                ErrorCode.DUPLICATE_PRODUCT_SKU,
                exception.getErrorCode()
        );

        verify(repository, never())
                .save(any(Product.class));
    }

    @Test
    void shouldRejectInvalidPriceWithoutAccessingRepository() {

        CreateProductRequest request =
                new CreateProductRequest(
                        "IP001",
                        "iPhone",
                        "",
                        new BigDecimal("-100")
                );

        assertThrows(
                BusinessException.class,
                () -> productService.create(request)
        );

        verifyNoInteractions(repository);
    }

    @Test
    void shouldGetProductById() {

        Product product = createProduct();

        when(repository.findById(product.getId()))
                .thenReturn(Optional.of(product));

        ProductResponse response =
                productService.getById(product.getId());

        assertEquals(
                product.getId(),
                response.id()
        );

        assertEquals(
                product.getName(),
                response.name()
        );

        verify(repository)
                .findById(product.getId());
    }

    @Test
    void shouldThrowExceptionWhenProductNotFound() {

        UUID id = UUID.randomUUID();

        when(repository.findById(id))
                .thenReturn(Optional.empty());

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> productService.getById(id)
        );

        assertEquals(
                ErrorCode.PRODUCT_NOT_FOUND,
                exception.getErrorCode()
        );
    }

    @Test
    void shouldReturnPaginatedProducts() {

        Product product = createProduct();

        PageQuery query = new PageQuery(0, 20);

        PageResult<Product> page = new PageResult<>(
                List.of(product),
                0,
                20,
                1,
                1
        );

        when(repository.findAll(query))
                .thenReturn(page);

        PageResult<ProductResponse> response =
                productService.findAll(query);

        assertEquals(1, response.content().size());
        assertEquals(1L, response.totalElements());
        assertEquals(1, response.totalPages());
        assertEquals(0, response.page());

        assertEquals(
                "IP001",
                response.content().getFirst().sku()
        );
    }

    @Test
    void shouldUpdateProduct() {

        Product product = createProduct();

        UpdateProductRequest request =
                new UpdateProductRequest(
                        "iPhone 16 Pro",
                        "Updated description",
                        new BigDecimal("25000000")
                );

        when(repository.findById(product.getId()))
                .thenReturn(Optional.of(product));

        when(repository.save(any(Product.class)))
                .thenAnswer(invocation ->
                        invocation.getArgument(0)
                );

        ProductResponse response =
                productService.update(
                        product.getId(),
                        request
                );

        assertEquals(
                "iPhone 16 Pro",
                response.name()
        );

        assertEquals(
                new BigDecimal("25000000"),
                response.price()
        );

        assertEquals(NOW, response.updatedAt());

        verify(repository).save(product);
    }

    @Test
    void shouldDeactivateProduct() {

        Product product = createProduct();

        when(repository.findById(product.getId()))
                .thenReturn(Optional.of(product));

        when(repository.save(any(Product.class)))
                .thenAnswer(invocation ->
                        invocation.getArgument(0)
                );

        ProductResponse response =
                productService.deactivate(product.getId());

        assertEquals(
                Product.Status.INACTIVE,
                response.status()
        );

        verify(repository).save(product);
    }

    @Test
    void shouldActivateProduct() {

        Product product = createProduct();

        product.deactivate(NOW.minusSeconds(30));

        when(repository.findById(product.getId()))
                .thenReturn(Optional.of(product));

        when(repository.save(any(Product.class)))
                .thenAnswer(invocation ->
                        invocation.getArgument(0)
                );

        ProductResponse response =
                productService.activate(product.getId());

        assertEquals(
                Product.Status.ACTIVE,
                response.status()
        );

        verify(repository).save(product);
    }
}