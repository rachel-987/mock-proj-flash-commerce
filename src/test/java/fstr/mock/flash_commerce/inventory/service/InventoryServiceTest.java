package fstr.mock.flash_commerce.inventory.service;

import fstr.mock.flash_commerce.catalog.service.ProductService;
import fstr.mock.flash_commerce.inventory.dto.*;
import fstr.mock.flash_commerce.inventory.model.Inventory;
import fstr.mock.flash_commerce.inventory.repository.InventoryRepository;
import fstr.mock.flash_commerce.shared.exception.*;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class InventoryServiceTest {

    @Mock
    private InventoryRepository repository;

    @Mock
    private ProductService productService;

    @Mock
    private PlatformTransactionManager transactionManager;

    private InventoryService inventoryService;

    private UUID productId;

    private Inventory inventory;

    private static final Instant NOW =
            Instant.parse("2026-01-01T00:00:00Z");

    @BeforeEach
    void setUp() {

        Clock clock = Clock.fixed(
                NOW,
                ZoneOffset.UTC
        );

        inventoryService = new InventoryService(
                repository,
                productService,
                clock
        );

        productId = UUID.randomUUID();

        inventory = Inventory.create(
                productId,
                100,
                NOW.minusSeconds(60)
        );
    }

    private void mockFindInventory() {

        when(repository.findByProductId(productId))
                .thenReturn(Optional.of(inventory));
    }

    private void mockFindInventoryForUpdate() {

        when(repository.findByProductIdForUpdate(productId))
                .thenReturn(Optional.of(inventory));
    }

    private void mockSaveInventory() {

        when(repository.save(any(Inventory.class)))
                .thenAnswer(invocation ->
                        invocation.getArgument(0)
                );
    }

    private void mockTransaction() {

        when(transactionManager.getTransaction(
                any(TransactionDefinition.class)
        )).thenAnswer(invocation ->
                new SimpleTransactionStatus()
        );
    }

    @Test
    void shouldCreateInventory() {

        when(repository.existsByProductId(productId))
                .thenReturn(false);

        mockSaveInventory();

        CreateInventoryRequest request =
                new CreateInventoryRequest(productId, 100);

        InventoryResponse response =
                inventoryService.create(request);

        assertEquals(productId, response.productId());
        assertEquals(100, response.totalStock());
        assertEquals(0, response.reservedStock());
        assertEquals(100, response.availableStock());

        verify(productService).getById(productId);

        verify(repository).save(any(Inventory.class));
    }

    @Test
    void shouldRejectInventoryWhenProductNotFound() {

        when(productService.getById(productId))
                .thenThrow(new BusinessException(
                        ErrorCode.PRODUCT_NOT_FOUND
                ));

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> inventoryService.create(
                        new CreateInventoryRequest(
                                productId,
                                100
                        )
                )
        );

        assertEquals(
                ErrorCode.PRODUCT_NOT_FOUND,
                exception.getErrorCode()
        );

        verifyNoInteractions(repository);
    }

    @Test
    void shouldRejectDuplicateInventory() {

        when(repository.existsByProductId(productId))
                .thenReturn(true);

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> inventoryService.create(
                        new CreateInventoryRequest(
                                productId,
                                100
                        )
                )
        );

        assertEquals(
                ErrorCode.INVENTORY_ALREADY_EXISTS,
                exception.getErrorCode()
        );

        verify(repository, never())
                .save(any(Inventory.class));
    }

    @Test
    void shouldGetInventoryById() {

        when(repository.findById(inventory.getId()))
                .thenReturn(Optional.of(inventory));

        InventoryResponse response =
                inventoryService.getById(inventory.getId());

        assertEquals(inventory.getId(), response.id());
        assertEquals(100, response.totalStock());
    }

    @Test
    void shouldGetInventoryByProductId() {

        mockFindInventory();

        InventoryResponse response =
                inventoryService.getByProductId(productId);

        assertEquals(productId, response.productId());
        assertEquals(100, response.availableStock());
    }

    @Test
    void shouldThrowExceptionWhenInventoryNotFound() {

        when(repository.findByProductId(productId))
                .thenReturn(Optional.empty());

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> inventoryService.getByProductId(productId)
        );

        assertEquals(
                ErrorCode.INVENTORY_NOT_FOUND,
                exception.getErrorCode()
        );
    }

    @Test
    void shouldRestockInventory() {

        mockFindInventoryForUpdate();
        mockSaveInventory();

        InventoryResponse response =
                inventoryService.restock(productId, 50);

        assertEquals(150, response.totalStock());
        assertEquals(150, response.availableStock());
        assertEquals(NOW, response.updatedAt());

        verify(repository).save(inventory);
    }

    @Test
    void shouldReserveStock() {

        Inventory updatedInventory = Inventory.restore(
                inventory.getId(),
                productId,
                100,
                30,
                NOW.minusSeconds(60),
                NOW,
                1L
        );

        when(repository.reserveStock(productId, 30, NOW))
                .thenReturn(true);

        when(repository.findByProductId(productId))
                .thenReturn(Optional.of(updatedInventory));

        InventoryResponse response =
                inventoryService.reserve(productId, 30);

        assertEquals(100, response.totalStock());
        assertEquals(30, response.reservedStock());
        assertEquals(70, response.availableStock());

        verify(repository).reserveStock(productId, 30, NOW);

        verify(repository).findByProductId(productId);

        verify(repository, never())
                .save(any(Inventory.class));
    }

    @Test
    void shouldRejectInsufficientStock() {

        when(repository.reserveStock(productId, 101, NOW))
                .thenReturn(false);

        when(repository.existsByProductId(productId))
                .thenReturn(true);

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> inventoryService.reserve(productId, 101)
        );

        assertEquals(
                ErrorCode.INSUFFICIENT_STOCK,
                exception.getErrorCode()
        );

        verify(repository, never())
                .save(any(Inventory.class));
    }

    @Test
    void shouldReleaseStock() {

        inventory.reserve(30, NOW.minusSeconds(30));

        mockFindInventoryForUpdate();
        mockSaveInventory();

        InventoryResponse response =
                inventoryService.release(productId, 10);

        assertEquals(100, response.totalStock());
        assertEquals(20, response.reservedStock());
        assertEquals(80, response.availableStock());

        verify(repository).save(inventory);
    }

    @Test
    void shouldConfirmStock() {

        inventory.reserve(30, NOW.minusSeconds(30));

        mockFindInventoryForUpdate();
        mockSaveInventory();

        InventoryResponse response =
                inventoryService.confirm(productId, 30);

        assertEquals(70, response.totalStock());
        assertEquals(0, response.reservedStock());
        assertEquals(70, response.availableStock());

        verify(repository).save(inventory);
    }

    @Test
    void shouldRejectConfirmWithoutReservedStock() {

        mockFindInventoryForUpdate();

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> inventoryService.confirm(productId, 10)
        );

        assertEquals(
                ErrorCode.INSUFFICIENT_RESERVED_STOCK,
                exception.getErrorCode()
        );

        verify(repository, never())
                .save(any(Inventory.class));
    }

//    @Test
//    void shouldRetryWhenOptimisticLockConflictOccurs() {
//
//        mockTransaction();
//
//        Inventory firstRead = Inventory.restore(
//                inventory.getId(),
//                productId,
//                100,
//                0,
//                NOW.minusSeconds(60),
//                NOW.minusSeconds(60),
//                0L
//        );
//
//        Inventory secondRead = Inventory.restore(
//                inventory.getId(),
//                productId,
//                100,
//                1,
//                NOW.minusSeconds(60),
//                NOW.minusSeconds(30),
//                1L
//        );
//
//        when(repository.findByProductId(productId))
//                .thenReturn(Optional.of(firstRead))
//                .thenReturn(Optional.of(secondRead));
//
//        when(repository.save(any(Inventory.class)))
//                .thenThrow(new OptimisticLockingFailureException(
//                        "Version conflict"
//                ))
//                .thenAnswer(invocation ->
//                        invocation.getArgument(0)
//                );
//
//        InventoryResponse response =
//                inventoryService.reserve(productId, 1);
//
//        assertEquals(2, response.reservedStock());
//        assertEquals(98, response.availableStock());
//
//        verify(repository, times(2))
//                .findByProductId(productId);
//
//        verify(repository, times(2))
//                .save(any(Inventory.class));
//
//        verify(transactionManager, times(2))
//                .getTransaction(any(TransactionDefinition.class));
//
//        verify(transactionManager, times(1))
//                .rollback(any(TransactionStatus.class));
//
//        verify(transactionManager, times(1))
//                .commit(any(TransactionStatus.class));
//    }

    @Test
    void shouldRejectReserveWhenInventoryNotFound() {

        when(repository.reserveStock(productId, 1, NOW))
                .thenReturn(false);

        when(repository.existsByProductId(productId))
                .thenReturn(false);

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> inventoryService.reserve(productId, 1)
        );

        assertEquals(
                ErrorCode.INVENTORY_NOT_FOUND,
                exception.getErrorCode()
        );
    }

    @Test
    void shouldRejectReserveWithNegativeQuantity() {

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> inventoryService.reserve(productId, -10)
        );

        assertEquals(
                ErrorCode.INVALID_STOCK_QUANTITY,
                exception.getErrorCode()
        );

        verifyNoInteractions(repository);
    }
}