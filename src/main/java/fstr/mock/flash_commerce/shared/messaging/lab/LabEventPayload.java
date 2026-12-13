package fstr.mock.flash_commerce.shared.messaging.lab;

import java.math.BigDecimal;
import java.util.UUID;

public record LabEventPayload(
        UUID paymentId,
        BigDecimal amount,
        String currency,
        String status
) {
}