package fstr.mock.flash_commerce.catalog.application.event;

import java.util.UUID;

public record ProductChangedEvent(
        UUID productId
) {
}