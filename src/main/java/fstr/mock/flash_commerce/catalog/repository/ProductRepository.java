package fstr.mock.flash_commerce.catalog.repository;

import fstr.mock.flash_commerce.catalog.model.Product;
import fstr.mock.flash_commerce.catalog.model.Sku;
import fstr.mock.flash_commerce.shared.pagination.PageQuery;
import fstr.mock.flash_commerce.shared.pagination.PageResult;

import java.util.Optional;
import java.util.UUID;

public interface ProductRepository {

    boolean existsBySku(Sku sku);

    Optional<Product> findById(UUID id);

    PageResult<Product> findAll(PageQuery query);

    Product save(Product product);
}