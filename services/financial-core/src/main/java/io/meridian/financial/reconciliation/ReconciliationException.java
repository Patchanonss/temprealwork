package io.meridian.financial.reconciliation;

import io.meridian.financial.domain.DomainException;
import io.meridian.financial.reporting.FinancialActivity;

import java.time.Instant;
import java.util.UUID;

public record ReconciliationException(UUID id,UUID runId,UUID lineId,UUID reference,FinancialActivity.Type activityType,
                                      StatementMatcher.ExceptionType type,Status status,Long expectedMinor,Long actualMinor,
                                      String reason,UUID resolutionJournalId,Instant createdAt,Instant updatedAt) {
    public enum Status { OPEN,INVESTIGATING,RESOLVED }

    public Status advance(boolean resolve) {
        Status next=resolve?Status.RESOLVED:Status.INVESTIGATING;
        if (status==next) return next;
        if (resolve && status!=Status.INVESTIGATING || !resolve && status!=Status.OPEN) {
            throw new DomainException("invalid_exception_status","Reconciliation exception cannot make this transition",409);
        }
        return next;
    }
}
