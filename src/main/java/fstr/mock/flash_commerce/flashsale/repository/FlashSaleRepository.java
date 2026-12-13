package fstr.mock.flash_commerce.flashsale.repository;

import fstr.mock.flash_commerce.flashsale.model.FlashSale;
import fstr.mock.flash_commerce.shared.pagination.PageQuery;
import fstr.mock.flash_commerce.shared.pagination.PageResult;

import java.util.Optional;
import java.util.UUID;

public interface FlashSaleRepository {

    Optional<FlashSale> findById(UUID id);

    Optional<FlashSale> findByIdForUpdate(UUID id);

    PageResult<FlashSale> findAll(PageQuery query);

    FlashSale save(FlashSale flashSale);
}