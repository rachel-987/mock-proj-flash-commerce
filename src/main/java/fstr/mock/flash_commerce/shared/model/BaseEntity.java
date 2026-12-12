package fstr.mock.flash_commerce.shared.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public abstract class BaseEntity {

    private final UUID id;
    private final Instant createdAt;
    private Instant updatedAt;

    protected BaseEntity(
            UUID id,
            Instant createdAt,
            Instant updatedAt
    ) {
        this.id = Objects.requireNonNull(id);
        this.createdAt = Objects.requireNonNull(createdAt);
        this.updatedAt = Objects.requireNonNull(updatedAt);

        if (updatedAt.isBefore(createdAt)) {
            throw new IllegalArgumentException(
                    "Invalid updatedAt"
            );
        }
    }

    protected void markUpdated(Instant now) {
        Objects.requireNonNull(now);

        if (now.isBefore(updatedAt)) {
            throw new IllegalArgumentException(
                    "Invalid update time"
            );
        }

        this.updatedAt = now;
    }

    public UUID getId() {
        return id;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}