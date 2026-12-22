package io.meridian.risk.risk;

import io.meridian.risk.domain.DomainException;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public record RiskAssessment(UUID id, UUID paymentId, String merchantId, String currency, long amountMinor,
                             String country, String merchantTier, Integer policyRevision,
                             long observedVelocity, long observedExposureMinor, Status status, String reason,
                             String reviewReason, String assignedTo, EscalationLevel escalationLevel,
                             String escalationNotes, Map<String, Object> explanation,
                             Instant assessedAt, Instant reviewedAt) {
    public enum Status { ALLOW, REVIEW, BLOCK, APPROVED, REJECTED }
    public enum EscalationLevel { NORMAL, ELEVATED, CRITICAL }

    public boolean permitted() {
        return status == Status.ALLOW || status == Status.APPROVED;
    }

    public Status review(boolean approve) {
        Status desired = approve ? Status.APPROVED : Status.REJECTED;
        if (status == desired) return desired;
        if (status != Status.REVIEW) {
            throw new DomainException("risk_review_closed", "Assessment is not awaiting review", 409);
        }
        return desired;
    }

    public DomainException denied() {
        return status == Status.REVIEW
                ? new DomainException("risk_review_required", "Payment requires manual risk review", 409)
                : new DomainException("risk_blocked", "Payment was blocked by risk policy or review", 403);
    }
}
