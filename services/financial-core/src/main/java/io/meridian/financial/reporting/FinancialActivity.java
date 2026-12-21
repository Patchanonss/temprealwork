package io.meridian.financial.reporting;

import java.time.Instant;
import java.util.UUID;

public record FinancialActivity(UUID journalId,UUID reference,Type type,long amountMinor,long feeMinor,
                                Instant occurredAt,UUID paymentId) {
    public enum Type { CAPTURE,REFUND,PAYOUT,SETTLEMENT,CHARGEBACK,REVERSAL }

    public record Key(Type type,UUID reference) {}
    public Key key() { return new Key(type,reference); }
}
