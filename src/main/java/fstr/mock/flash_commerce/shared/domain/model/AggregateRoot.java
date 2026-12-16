package fstr.mock.flash_commerce.shared.domain.model;

import java.time.Instant;
import java.util.UUID;

public abstract class AggregateRoot extends BaseEntity {

    protected AggregateRoot(UUID id, Instant createdAt, Instant updatedAt) {
        super(id, createdAt, updatedAt);
    }
}