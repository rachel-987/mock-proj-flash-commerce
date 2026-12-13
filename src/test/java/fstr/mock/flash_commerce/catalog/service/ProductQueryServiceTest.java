package fstr.mock.flash_commerce.catalog.service;

import fstr.mock.flash_commerce.catalog.cache.ProductCache;
import fstr.mock.flash_commerce.catalog.dto.ProductResponse;
import fstr.mock.flash_commerce.catalog.model.Product;

import fstr.mock.flash_commerce.shared.exception.BusinessException;
import fstr.mock.flash_commerce.shared.exception.ErrorCode;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.mockito.Mock;
import org.mockito.InjectMocks;
import org.mockito.InOrder;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ProductQueryServiceTest {

    @Mock
    private ProductService productService;

    @Mock
    private ProductCache productCache;

    @InjectMocks
    private ProductQueryService queryService;

    private UUID productId;

    private ProductResponse product;

    @BeforeEach
    void setUp() {

        productId = UUID.randomUUID();

        Instant now = Instant.parse(
                "2026-12-20T04:00:00Z"
        );

        product = new ProductResponse(
                productId,
                "SS-S24-256GB",
                "Samsung Galaxy S24",
                "Product cache test",
                new BigDecimal("18000000"),
                Product.Status.ACTIVE,
                now,
                now
        );
    }

    // ========================================
    // TC01 - CACHE HIT
    // ========================================

    @Test
    void shouldReturnCachedProductWithoutQueryingDatabase() {

        when(productCache.get(productId))
                .thenReturn(Optional.of(product));

        ProductResponse response =
                queryService.getById(productId);

        assertEquals(product, response);

        verify(productCache).get(productId);

        verifyNoInteractions(productService);

        verify(productCache, never())
                .put(any(ProductResponse.class));
    }

    // ========================================
    // TC02 - CACHE MISS
    // ========================================

    @Test
    void shouldLoadProductFromDatabaseWhenCacheMiss() {

        when(productCache.get(productId))
                .thenReturn(Optional.empty());

        when(productService.getById(productId))
                .thenReturn(product);

        ProductResponse response =
                queryService.getById(productId);

        assertEquals(product, response);

        verify(productService).getById(productId);

        verify(productCache).put(product);
    }

    // ========================================
    // TC03 - EXECUTION ORDER
    // ========================================

    @Test
    void shouldCheckCacheBeforeDatabaseAndPopulateCache() {

        when(productCache.get(productId))
                .thenReturn(Optional.empty());

        when(productService.getById(productId))
                .thenReturn(product);

        queryService.getById(productId);

        InOrder inOrder = inOrder(
                productCache,
                productService
        );

        inOrder.verify(productCache)
                .get(productId);

        inOrder.verify(productService)
                .getById(productId);

        inOrder.verify(productCache)
                .put(product);
    }

    // ========================================
    // TC04 - PRODUCT NOT FOUND
    // ========================================

    @Test
    void shouldNotPopulateCacheWhenProductNotFound() {

        when(productCache.get(productId))
                .thenReturn(Optional.empty());

        when(productService.getById(productId))
                .thenThrow(
                        new BusinessException(
                                ErrorCode.PRODUCT_NOT_FOUND
                        )
                );

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> queryService.getById(productId)
        );

        assertEquals(
                ErrorCode.PRODUCT_NOT_FOUND,
                ex.getErrorCode()
        );

        verify(productCache, never())
                .put(any(ProductResponse.class));
    }

    // ========================================
    // TC05 - MULTIPLE CACHE HITS
    // ========================================

    @Test
    void shouldNotQueryDatabaseForRepeatedCacheHits() {

        when(productCache.get(productId))
                .thenReturn(Optional.of(product));

        for (int i = 0; i < 100; i++) {

            ProductResponse response =
                    queryService.getById(productId);

            assertEquals(product, response);
        }

        verify(productCache, times(100))
                .get(productId);

        verifyNoInteractions(productService);

        verify(productCache, never())
                .put(any(ProductResponse.class));
    }
}