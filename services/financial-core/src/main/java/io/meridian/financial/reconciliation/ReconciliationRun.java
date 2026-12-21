package io.meridian.financial.reconciliation;

import java.time.Instant;
import java.util.UUID;
import java.util.List;
import io.meridian.financial.reporting.FinancialActivity;

public record ReconciliationRun(UUID id,String merchantId,String providerReference,String currency,Instant from,Instant to,List<FinancialActivity.Type> types,
                                Status status,int expectedCount,int lineCount,int exceptionCount,long unresolvedCount,Instant createdAt) {
    public enum Status { MATCHED,EXCEPTIONS,RESOLVED }
}
