package fstr.mock.flash_commerce.inventory.service;

import fstr.mock.flash_commerce.catalog.service.ProductService;
import fstr.mock.flash_commerce.inventory.dto.*;
import fstr.mock.flash_commerce.inventory.model.Inventory;
import fstr.mock.flash_commerce.inventory.repository.InventoryRepository;
import fstr.mock.flash_commerce.shared.exception.*;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.UUID;

import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.concurrent.ThreadLocalRandom;

@Service
@Transactional(readOnly = true)
public class InventoryService {

    private final InventoryRepository repository;
    private final ProductService productService;
    private final Clock clock;
    private static final int MAX_ATTEMPTS = 20;

    private final TransactionTemplate transactionTemplate;

    public InventoryService(
            InventoryRepository repository,
            ProductService productService,
            Clock clock,
            PlatformTransactionManager transactionManager
    ) {
        this.repository = repository;
        this.productService = productService;
        this.clock = clock;

        this.transactionTemplate =
                new TransactionTemplate(transactionManager);

        this.transactionTemplate.setPropagationBehavior(
                TransactionDefinition.PROPAGATION_REQUIRES_NEW
        );
    }

    @Transactional
    public InventoryResponse create(
            CreateInventoryRequest request
    ) {
        UUID productId = request.productId();

        // Check whether product exists
        productService.getById(productId);

        if (repository.existsByProductId(productId)) {
            throw new BusinessException(
                    ErrorCode.INVENTORY_ALREADY_EXISTS
            );
        }

        Inventory inventory = Inventory.create(
                productId,
                request.initialStock(),
                clock.instant()
        );

        return save(inventory);
    }

    public InventoryResponse getById(UUID id) {

        Inventory inventory = repository.findById(id)
                .orElseThrow(() -> new BusinessException(
                        ErrorCode.INVENTORY_NOT_FOUND
                ));

        return InventoryResponse.from(inventory);
    }

    public InventoryResponse getByProductId(UUID productId) {

        return InventoryResponse.from(
                findInventory(productId)
        );
    }

    @Transactional
    public InventoryResponse restock(
            UUID productId,
            long quantity
    ) {
        Inventory inventory = findInventory(productId);

        inventory.restock(quantity, clock.instant());

        return save(inventory);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public InventoryResponse reserve(
            UUID productId,
            long quantity
    ) {

        for (int attempt = 1;
             attempt <= MAX_ATTEMPTS;
             attempt++) {

            try {

                return transactionTemplate.execute(status -> {

                    Inventory inventory =
                            findInventory(productId);

                    inventory.reserve(
                            quantity,
                            clock.instant()
                    );

                    return save(inventory);
                });

            } catch (OptimisticLockingFailureException ex) {

                if (attempt == MAX_ATTEMPTS) {

                    throw new BusinessException(
                            ErrorCode.INVENTORY_CONFLICT,
                            "Inventory is busy. Please try again."
                    );
                }

                backoff(attempt);
            }
        }

        throw new IllegalStateException(
                "Unexpected retry termination"
        );
    }

    @Transactional
    public InventoryResponse release(
            UUID productId,
            long quantity
    ) {
        Inventory inventory = findInventory(productId);

        inventory.release(quantity, clock.instant());

        return save(inventory);
    }

    @Transactional
    public InventoryResponse confirm(
            UUID productId,
            long quantity
    ) {
        Inventory inventory = findInventory(productId);

        inventory.confirm(quantity, clock.instant());

        return save(inventory);
    }

    private Inventory findInventory(UUID productId) {

        return repository.findByProductId(productId)
                .orElseThrow(() -> new BusinessException(
                        ErrorCode.INVENTORY_NOT_FOUND
                ));
    }

    private InventoryResponse save(Inventory inventory) {

        Inventory saved = repository.save(inventory);

        return InventoryResponse.from(saved);
    }

    private void backoff(int attempt) {

        long maxDelay = Math.min(
                50L,
                attempt * 5L
        );

        long delay = ThreadLocalRandom.current()
                .nextLong(1, maxDelay + 1);

        try {

            Thread.sleep(delay);

        } catch (InterruptedException ex) {

            Thread.currentThread().interrupt();

            throw new IllegalStateException(
                    "Inventory retry interrupted",
                    ex
            );
        }
    }
}