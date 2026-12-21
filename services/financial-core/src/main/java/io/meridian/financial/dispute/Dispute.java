package io.meridian.financial.dispute;

import io.meridian.financial.domain.DomainException;

import java.time.Instant;
import java.util.UUID;

public record Dispute(UUID id,String merchantId,UUID paymentId,String providerReference,String currency,
                      long amountMinor,String reason,Instant deadline,Status status,long chargedPendingMinor,
                      long chargedAvailableMinor,long chargedDebtMinor,String resolutionReason,Instant createdAt,Instant updatedAt) {
    public enum Status { OPEN,EVIDENCE_SUBMITTED,WON,LOST }
    public enum Outcome { WON,LOST }

    public boolean overdue(Instant now) { return status==Status.OPEN && !deadline.isAfter(now); }

    public void requireOpen(Instant now) {
        if (status!=Status.OPEN) throw invalidState();
        if (overdue(now)) throw new DomainException("evidence_deadline_passed","Evidence deadline has passed",409);
    }

    public Status resolve(Outcome outcome,Instant now,boolean accept) {
        Status desired=outcome==Outcome.WON?Status.WON:Status.LOST;
        if (status==desired) return desired;
        if (status==Status.WON || status==Status.LOST) throw invalidState();
        if (outcome==Outcome.WON && status!=Status.EVIDENCE_SUBMITTED) throw invalidState();
        if (outcome==Outcome.LOST && status==Status.OPEN && !accept && !overdue(now)) {
            throw new DomainException("evidence_window_open","Cannot close as lost before the evidence deadline unless liability is accepted",409);
        }
        return desired;
    }

    private DomainException invalidState() {
        return new DomainException("invalid_dispute_status","Dispute operation invalid in "+status,409);
    }
}
