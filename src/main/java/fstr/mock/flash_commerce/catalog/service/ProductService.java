package fstr.mock.flash_commerce.catalog.service;

import fstr.mock.flash_commerce.catalog.dto.CreateProductRequest;
import fstr.mock.flash_commerce.catalog.dto.ProductResponse;
import fstr.mock.flash_commerce.catalog.dto.UpdateProductRequest;
import fstr.mock.flash_commerce.shared.model.Money;
import fstr.mock.flash_commerce.catalog.model.Product;
import fstr.mock.flash_commerce.catalog.model.Sku;
import fstr.mock.flash_commerce.catalog.repository.ProductRepository;
import fstr.mock.flash_commerce.shared.exception.BusinessException;
import fstr.mock.flash_commerce.shared.exception.ErrorCode;
import fstr.mock.flash_commerce.shared.pagination.PageQuery;
import fstr.mock.flash_commerce.shared.pagination.PageResult;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.UUID;
import fstr.mock.flash_commerce.catalog.event.ProductChangedEvent;
import org.springframework.context.ApplicationEventPublisher;

@Service
@Transactional(readOnly = true)
public class ProductService {

    private final ProductRepository repository;
    private final Clock clock;
    private final ApplicationEventPublisher eventPublisher;

    public ProductService(
            ProductRepository repository,
            Clock clock, ApplicationEventPublisher eventPublisher
    ) {
        this.repository = repository;
        this.clock = clock;
        this.eventPublisher = eventPublisher;
    }

    @Transactional
    public ProductResponse create(
            CreateProductRequest request
    ) {
        Sku sku = Sku.of(request.sku());

        Product product = Product.create(
                sku,
                request.name(),
                request.description(),
                Money.of(request.price()),
                clock.instant()
        );

        if (repository.existsBySku(sku)) {
            throw new BusinessException(
                    ErrorCode.DUPLICATE_PRODUCT_SKU
            );
        }

        return ProductResponse.from(
                repository.save(product)
        );
    }

    public ProductResponse getById(UUID id) {
        return ProductResponse.from(findProduct(id));
    }

    public PageResult<ProductResponse> findAll(
            PageQuery query
    ) {
        return repository.findAll(query)
                .map(ProductResponse::from);
    }

    @Transactional
    public ProductResponse update(
            UUID id,
            UpdateProductRequest request
    ) {
        Product product = findProduct(id);

        product.update(
                request.name(),
                request.description(),
                Money.of(request.price()),
                clock.instant()
        );

        return saveAndPublish(product);
    }

    @Transactional
    public ProductResponse activate(UUID id) {
        Product product = findProduct(id);

        product.activate(clock.instant());

        return saveAndPublish(product);
    }

    @Transactional
    public ProductResponse deactivate(UUID id) {
        Product product = findProduct(id);

        product.deactivate(clock.instant());

        return saveAndPublish(product);
    }

    private Product findProduct(UUID id) {
        return repository.findById(id)
                .orElseThrow(() ->
                        new BusinessException(
                                ErrorCode.PRODUCT_NOT_FOUND
                        )
                );
    }

    private ProductResponse saveAndPublish(Product product) {

        Product savedProduct = repository.save(product);

        eventPublisher.publishEvent(
                new ProductChangedEvent(savedProduct.getId())
        );

        return ProductResponse.from(savedProduct);
    }
}