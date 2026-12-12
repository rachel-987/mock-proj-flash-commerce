package fstr.mock.flash_commerce.catalog.persistence;

import fstr.mock.flash_commerce.catalog.model.Product;
import fstr.mock.flash_commerce.catalog.model.Sku;
import fstr.mock.flash_commerce.catalog.repository.ProductRepository;
import fstr.mock.flash_commerce.shared.exception.BusinessException;
import fstr.mock.flash_commerce.shared.exception.ErrorCode;
import fstr.mock.flash_commerce.shared.pagination.PageQuery;
import fstr.mock.flash_commerce.shared.pagination.PageResult;
import org.hibernate.exception.ConstraintViolationException;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public class ProductPersistenceAdapter
        implements ProductRepository {

    private final ProductJpaRepository jpaRepository;

    public ProductPersistenceAdapter(
            ProductJpaRepository jpaRepository
    ) {
        this.jpaRepository = jpaRepository;
    }

    @Override
    public boolean existsBySku(Sku sku) {
        return jpaRepository.existsBySku(sku.value());
    }

    @Override
    public Optional<Product> findById(UUID id) {
        return jpaRepository.findById(id)
                .map(ProductJpaEntity::toDomain);
    }

    @Override
    public PageResult<Product> findAll(PageQuery query) {

        PageRequest pageable = PageRequest.of(
                query.page(),
                query.size(),
                Sort.by(
                        Sort.Order.desc("createdAt"),
                        Sort.Order.desc("id")
                )
        );

        Page<ProductJpaEntity> page =
                jpaRepository.findAll(pageable);

        return new PageResult<>(
                page.getContent()
                        .stream()
                        .map(ProductJpaEntity::toDomain)
                        .toList(),
                page.getNumber(),
                page.getSize(),
                page.getTotalElements(),
                page.getTotalPages()
        );
    }

    @Override
    public Product save(Product product) {
        try {
            ProductJpaEntity entity =
                    ProductJpaEntity.from(product);

            ProductJpaEntity saved =
                    jpaRepository.saveAndFlush(entity);

            return saved.toDomain();

        } catch (DataIntegrityViolationException ex) {

            if (isDuplicateSku(ex)) {
                throw new BusinessException(
                        ErrorCode.DUPLICATE_PRODUCT_SKU
                );
            }

            throw ex;
        }
    }

    private boolean isDuplicateSku(Throwable exception) {

        Throwable cause = exception;

        while (cause != null) {

            if (cause instanceof ConstraintViolationException violation) {
                return "uk_products_sku"
                        .equalsIgnoreCase(
                                violation.getConstraintName()
                        );
            }

            cause = cause.getCause();
        }

        return false;
    }
}