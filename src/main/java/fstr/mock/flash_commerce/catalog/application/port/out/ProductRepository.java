package fstr.mock.flash_commerce.catalog.application.port.out;

import fstr.mock.flash_commerce.catalog.domain.model.Product;
import fstr.mock.flash_commerce.catalog.domain.model.Sku;
import fstr.mock.flash_commerce.shared.application.pagination.PageQuery;
import fstr.mock.flash_commerce.shared.application.pagination.PageResult;

import java.util.Optional;
import java.util.UUID;

public interface ProductRepository {

    boolean existsBySku(Sku sku);

    Optional<Product> findById(UUID id);

    PageResult<Product> findAll(PageQuery query);

    Product save(Product product);
}