package fstr.mock.flash_commerce.flashsale.service;

import fstr.mock.flash_commerce.catalog.dto.ProductResponse;
import fstr.mock.flash_commerce.catalog.model.Product;
import fstr.mock.flash_commerce.catalog.service.ProductService;

import fstr.mock.flash_commerce.inventory.dto.InventoryResponse;
import fstr.mock.flash_commerce.inventory.service.InventoryService;

import fstr.mock.flash_commerce.flashsale.dto.CreateFlashSaleRequest;
import fstr.mock.flash_commerce.flashsale.dto.FlashSaleResponse;
import fstr.mock.flash_commerce.flashsale.model.FlashSale;
import fstr.mock.flash_commerce.flashsale.repository.FlashSaleRepository;

import fstr.mock.flash_commerce.shared.exception.BusinessException;
import fstr.mock.flash_commerce.shared.exception.ErrorCode;
import fstr.mock.flash_commerce.shared.model.Money;
import fstr.mock.flash_commerce.shared.pagination.PageQuery;
import fstr.mock.flash_commerce.shared.pagination.PageResult;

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
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class FlashSaleServiceTest {

    private static final Instant NOW =
            Instant.parse("2026-12-20T04:00:00Z");

    private static final Instant START =
            NOW.plusSeconds(3600);

    private static final Instant END =
            START.plusSeconds(3600);

    private static final BigDecimal ORIGINAL_PRICE =
            new BigDecimal("18000000");

    private static final BigDecimal SALE_PRICE =
            new BigDecimal("12000000");

    @Mock
    private FlashSaleRepository repository;

    @Mock
    private ProductService productService;

    @Mock
    private InventoryService inventoryService;

    private FlashSaleService service;

    private UUID productId;

    private FlashSale flashSale;

    private CreateFlashSaleRequest request;

    @BeforeEach
    void setUp() {

        productId = UUID.randomUUID();

        service = createServiceAt(NOW);

        request = new CreateFlashSaleRequest(
                productId,
                "Samsung Super Flash Sale",
                SALE_PRICE,
                50,
                1,
                START,
                END
        );

        flashSale = FlashSale.create(
                productId,
                request.name(),
                Money.of(ORIGINAL_PRICE),
                Money.of(SALE_PRICE),
                50,
                1,
                START,
                END,
                NOW
        );
    }

    // ================================
    // CREATE
    // ================================

    @Test
    void shouldCreateFlashSale() {

        mockProduct(Product.Status.ACTIVE);

        mockInventory();

        mockSaveFlashSale();

        FlashSaleResponse response =
                service.create(request);

        assertNotNull(response.id());

        assertEquals(productId, response.productId());

        assertEquals(
                ORIGINAL_PRICE,
                response.originalPrice()
        );

        assertEquals(
                SALE_PRICE,
                response.salePrice()
        );

        assertEquals(50, response.totalQuantity());

        assertEquals(50, response.availableQuantity());

        assertEquals(
                FlashSale.Status.DRAFT,
                response.status()
        );

        assertFalse(response.active());

        verify(productService).getById(productId);

        verify(inventoryService)
                .getByProductId(productId);

        verify(repository)
                .save(any(FlashSale.class));
    }

    @Test
    void shouldRejectCreateWhenProductNotFound() {

        when(productService.getById(productId))
                .thenThrow(new BusinessException(
                        ErrorCode.PRODUCT_NOT_FOUND
                ));

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.create(request)
        );

        assertEquals(
                ErrorCode.PRODUCT_NOT_FOUND,
                ex.getErrorCode()
        );

        verifyNoInteractions(inventoryService);

        verifyNoInteractions(repository);
    }

    @Test
    void shouldRejectCreateWhenProductInactive() {

        mockProduct(Product.Status.INACTIVE);

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.create(request)
        );

        assertEquals(
                ErrorCode.FLASH_SALE_PRODUCT_INACTIVE,
                ex.getErrorCode()
        );

        verifyNoInteractions(inventoryService);

        verifyNoInteractions(repository);
    }

    @Test
    void shouldRejectCreateWhenInventoryNotFound() {

        mockProduct(Product.Status.ACTIVE);

        when(inventoryService.getByProductId(productId))
                .thenThrow(new BusinessException(
                        ErrorCode.INVENTORY_NOT_FOUND
                ));

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.create(request)
        );

        assertEquals(
                ErrorCode.INVENTORY_NOT_FOUND,
                ex.getErrorCode()
        );

        verifyNoInteractions(repository);
    }

    @Test
    void shouldRejectCreateWithInvalidSalePrice() {

        mockProduct(Product.Status.ACTIVE);

        mockInventory();

        CreateFlashSaleRequest invalidRequest =
                new CreateFlashSaleRequest(
                        productId,
                        "Invalid Price",
                        new BigDecimal("20000000"),
                        50,
                        1,
                        START,
                        END
                );

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.create(invalidRequest)
        );

        assertEquals(
                ErrorCode.INVALID_FLASH_SALE_PRICE,
                ex.getErrorCode()
        );

        verify(repository, never())
                .save(any(FlashSale.class));
    }

    // ================================
    // GET
    // ================================

    @Test
    void shouldGetFlashSaleById() {

        mockFindFlashSale();

        FlashSaleResponse response =
                service.getById(flashSale.getId());

        assertEquals(
                flashSale.getId(),
                response.id()
        );

        assertEquals(productId, response.productId());

        assertEquals(
                FlashSale.Status.DRAFT,
                response.status()
        );

        verify(repository)
                .findById(flashSale.getId());
    }

    @Test
    void shouldRejectWhenFlashSaleNotFound() {

        UUID id = UUID.randomUUID();

        when(repository.findById(id))
                .thenReturn(Optional.empty());

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.getById(id)
        );

        assertEquals(
                ErrorCode.FLASH_SALE_NOT_FOUND,
                ex.getErrorCode()
        );
    }

    @Test
    void shouldFindAllFlashSales() {

        PageQuery query = new PageQuery(0, 20);

        PageResult<FlashSale> result =
                new PageResult<>(
                        List.of(flashSale),
                        0,
                        20,
                        1,
                        1
                );

        when(repository.findAll(query))
                .thenReturn(result);

        PageResult<FlashSaleResponse> response =
                service.findAll(query);

        assertEquals(1, response.content().size());

        assertEquals(1, response.totalElements());

        assertEquals(
                flashSale.getId(),
                response.content().getFirst().id()
        );

        verify(repository).findAll(query);
    }

    // ================================
    // PUBLISH
    // ================================

    @Test
    void shouldPublishFlashSale() {

        mockFindFlashSaleForUpdate();

        mockProduct(Product.Status.ACTIVE);

        mockInventory();

        mockSaveFlashSale();

        FlashSaleResponse response =
                service.publish(flashSale.getId());

        assertEquals(
                FlashSale.Status.PUBLISHED,
                response.status()
        );

        assertFalse(response.active());

        verify(repository)
                .findByIdForUpdate(flashSale.getId());

        verify(repository).save(flashSale);
    }

    @Test
    void shouldRejectPublishingTwice() {

        flashSale.publish(NOW);

        mockFindFlashSaleForUpdate();

        mockProduct(Product.Status.ACTIVE);

        mockInventory();

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.publish(flashSale.getId())
        );

        assertEquals(
                ErrorCode.INVALID_FLASH_SALE_STATE,
                ex.getErrorCode()
        );

        verify(repository, never())
                .save(any(FlashSale.class));
    }

    // ================================
    // CANCEL
    // ================================

    @Test
    void shouldCancelFlashSale() {

        mockFindFlashSaleForUpdate();

        mockSaveFlashSale();

        FlashSaleResponse response =
                service.cancel(flashSale.getId());

        assertEquals(
                FlashSale.Status.CANCELLED,
                response.status()
        );

        assertFalse(response.active());

        verify(repository).save(flashSale);
    }

    // ================================
    // END
    // ================================

    @Test
    void shouldRejectEndingBeforeEndTime() {

        flashSale.publish(NOW);

        mockFindFlashSaleForUpdate();

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.end(flashSale.getId())
        );

        assertEquals(
                ErrorCode.INVALID_FLASH_SALE_TIME,
                ex.getErrorCode()
        );

        verify(repository, never())
                .save(any(FlashSale.class));
    }

    @Test
    void shouldEndFlashSale() {

        flashSale.publish(NOW);

        service = createServiceAt(END);

        mockFindFlashSaleForUpdate();

        mockSaveFlashSale();

        FlashSaleResponse response =
                service.end(flashSale.getId());

        assertEquals(
                FlashSale.Status.ENDED,
                response.status()
        );

        assertFalse(response.active());

        verify(repository).save(flashSale);
    }

    // ================================
    // HELPERS
    // ================================

    private FlashSaleService createServiceAt(
            Instant instant
    ) {

        Clock clock = Clock.fixed(
                instant,
                ZoneOffset.UTC
        );

        return new FlashSaleService(
                repository,
                productService,
                inventoryService,
                clock
        );
    }

    private void mockProduct(Product.Status status) {

        ProductResponse product = new ProductResponse(
                productId,
                "SS-S24-256GB",
                "Samsung Galaxy S24",
                "Flash Sale Product",
                ORIGINAL_PRICE,
                status,
                NOW,
                NOW
        );

        when(productService.getById(productId))
                .thenReturn(product);
    }

    private void mockInventory() {

        InventoryResponse inventory =
                new InventoryResponse(
                        UUID.randomUUID(),
                        productId,
                        100,
                        0,
                        100,
                        NOW,
                        NOW
                );

        when(inventoryService.getByProductId(productId))
                .thenReturn(inventory);
    }

    private void mockFindFlashSale() {

        when(repository.findById(flashSale.getId()))
                .thenReturn(Optional.of(flashSale));
    }

    private void mockFindFlashSaleForUpdate() {

        when(repository.findByIdForUpdate(
                flashSale.getId()
        )).thenReturn(Optional.of(flashSale));
    }

    private void mockSaveFlashSale() {

        when(repository.save(any(FlashSale.class)))
                .thenAnswer(invocation ->
                        invocation.getArgument(0)
                );
    }
}