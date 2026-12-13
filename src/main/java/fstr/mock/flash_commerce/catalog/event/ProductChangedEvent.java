package fstr.mock.flash_commerce.catalog.event;

import java.util.UUID;

public record ProductChangedEvent(
        UUID productId
) {
}