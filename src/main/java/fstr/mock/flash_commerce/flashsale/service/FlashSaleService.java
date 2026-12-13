package fstr.mock.flash_commerce.flashsale.service;

import fstr.mock.flash_commerce.catalog.dto.ProductResponse;
import fstr.mock.flash_commerce.catalog.model.Product;
import fstr.mock.flash_commerce.catalog.service.ProductService;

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

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
public class FlashSaleService {

    private final FlashSaleRepository repository;

    private final ProductService productService;

    private final InventoryService inventoryService;

    private final Clock clock;

    public FlashSaleService(
            FlashSaleRepository repository,
            ProductService productService,
            InventoryService inventoryService,
            Clock clock
    ) {
        this.repository = repository;
        this.productService = productService;
        this.inventoryService = inventoryService;
        this.clock = clock;
    }

    @Transactional
    public FlashSaleResponse create(
            CreateFlashSaleRequest request
    ) {
        ProductResponse product =
                getActiveProduct(request.productId());

        inventoryService.getByProductId(
                request.productId()
        );

        Instant now = clock.instant();

        FlashSale flashSale = FlashSale.create(
                request.productId(),
                request.name(),

                Money.of(product.price()),
                Money.of(request.salePrice()),

                request.totalQuantity(),
                request.maxPerCustomer(),

                request.startAt(),
                request.endAt(),

                now
        );

        return save(flashSale, now);
    }

    public FlashSaleResponse getById(UUID id) {

        return FlashSaleResponse.from(
                findFlashSale(id),
                clock.instant()
        );
    }

    public PageResult<FlashSaleResponse> findAll(
            PageQuery query
    ) {
        PageResult<FlashSale> result =
                repository.findAll(query);

        Instant now = clock.instant();

        return new PageResult<>(
                result.content()
                        .stream()
                        .map(f -> FlashSaleResponse.from(f, now))
                        .toList(),
                result.page(),
                result.size(),
                result.totalElements(),
                result.totalPages()
        );
    }

    @Transactional
    public FlashSaleResponse publish(UUID id) {

        FlashSale flashSale = findFlashSaleForUpdate(id);

        getActiveProduct(flashSale.getProductId());

        inventoryService.getByProductId(
                flashSale.getProductId()
        );

        Instant now = clock.instant();

        flashSale.publish(now);

        return save(flashSale, now);
    }

    @Transactional
    public FlashSaleResponse cancel(UUID id) {

        FlashSale flashSale = findFlashSaleForUpdate(id);

        Instant now = clock.instant();

        flashSale.cancel(now);

        return save(flashSale, now);
    }

    @Transactional
    public FlashSaleResponse end(UUID id) {

        FlashSale flashSale = findFlashSaleForUpdate(id);

        Instant now = clock.instant();

        flashSale.end(now);

        return save(flashSale, now);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public FlashSaleResponse getByIdForUpdate(UUID id) {

        FlashSale flashSale = findFlashSaleForUpdate(id);

        return FlashSaleResponse.from(
                flashSale,
                clock.instant()
        );
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public FlashSaleResponse reserve(
            UUID id,
            long quantity
    ) {
        FlashSale flashSale = findFlashSaleForUpdate(id);

        getActiveProduct(flashSale.getProductId());

        Instant now = clock.instant();

        flashSale.reserve(quantity, now);

        return save(flashSale, now);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public FlashSaleResponse release(
            UUID id,
            long quantity
    ) {
        FlashSale flashSale = findFlashSaleForUpdate(id);

        Instant now = clock.instant();

        flashSale.release(quantity, now);

        return save(flashSale, now);
    }

    private FlashSale findFlashSale(UUID id) {

        return repository.findById(id)
                .orElseThrow(() -> new BusinessException(
                        ErrorCode.FLASH_SALE_NOT_FOUND
                ));
    }

    private FlashSale findFlashSaleForUpdate(UUID id) {

        return repository.findByIdForUpdate(id)
                .orElseThrow(() -> new BusinessException(
                        ErrorCode.FLASH_SALE_NOT_FOUND
                ));
    }

    private ProductResponse getActiveProduct(UUID productId) {

        ProductResponse product =
                productService.getById(productId);

        if (product.status() != Product.Status.ACTIVE) {
            throw new BusinessException(
                    ErrorCode.FLASH_SALE_PRODUCT_INACTIVE
            );
        }

        return product;
    }

    private FlashSaleResponse save(
            FlashSale flashSale,
            Instant now
    ) {
        return FlashSaleResponse.from(
                repository.save(flashSale),
                now
        );
    }
}