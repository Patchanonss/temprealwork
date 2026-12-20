package io.meridian.financial.domain;

import java.util.UUID;

public record PaymentCommand(UUID id, String merchantId, String key, UUID paymentId,
                             Payment.Operation operation, String fingerprint, long amountMinor,
                             String state, Payment result, Payment.Outcome outcome) {
    public boolean completed() { return "COMPLETED".equals(state); }
}
