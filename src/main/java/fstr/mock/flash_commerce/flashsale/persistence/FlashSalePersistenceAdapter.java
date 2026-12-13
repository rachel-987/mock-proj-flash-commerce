package fstr.mock.flash_commerce.flashsale.persistence;

import fstr.mock.flash_commerce.flashsale.model.FlashSale;
import fstr.mock.flash_commerce.flashsale.repository.FlashSaleRepository;
import fstr.mock.flash_commerce.shared.pagination.PageQuery;
import fstr.mock.flash_commerce.shared.pagination.PageResult;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public class FlashSalePersistenceAdapter
        implements FlashSaleRepository {

    private final FlashSaleJpaRepository jpaRepository;

    public FlashSalePersistenceAdapter(
            FlashSaleJpaRepository jpaRepository
    ) {
        this.jpaRepository = jpaRepository;
    }

    @Override
    public Optional<FlashSale> findById(UUID id) {

        return jpaRepository.findById(id)
                .map(FlashSaleJpaEntity::toDomain);
    }

    @Override
    public Optional<FlashSale> findByIdForUpdate(UUID id) {

        return jpaRepository.findByIdForUpdate(id)
                .map(FlashSaleJpaEntity::toDomain);
    }

    @Override
    public PageResult<FlashSale> findAll(PageQuery query) {

        PageRequest pageable = PageRequest.of(
                query.page(),
                query.size(),
                Sort.by(
                        Sort.Order.desc("createdAt"),
                        Sort.Order.desc("id")
                )
        );

        Page<FlashSale> page = jpaRepository.findAll(pageable)
                .map(FlashSaleJpaEntity::toDomain);

        return new PageResult<>(
                page.getContent(),
                page.getNumber(),
                page.getSize(),
                page.getTotalElements(),
                page.getTotalPages()
        );
    }

    @Override
    public FlashSale save(FlashSale flashSale) {

        FlashSaleJpaEntity entity =
                FlashSaleJpaEntity.from(flashSale);

        return jpaRepository.saveAndFlush(entity)
                .toDomain();
    }
}