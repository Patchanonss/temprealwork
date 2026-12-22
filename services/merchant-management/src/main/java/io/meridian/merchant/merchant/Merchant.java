package io.meridian.merchant.merchant;

import io.meridian.merchant.domain.DomainException;

import java.time.Instant;
import java.util.List;

public record Merchant(String merchantId, String legalName, String country, Status status,
                       RiskTier riskTier, String taxId, Boolean kycEnforcementOverride,
                       Instant createdAt, Instant updatedAt) {
    public enum Status { DRAFT, SUBMITTED, ACTIVE, REJECTED, SUSPENDED }
    public enum Action { SUBMIT, APPROVE, REJECT, SUSPEND, RESUME }
    public enum Role { ADMIN, PAYMENTS, READ_ONLY }
    public enum RiskTier { STANDARD, GROWTH, ENTERPRISE, HIGH_RISK }

    public Status transition(Action action) {
        return switch (action) {
            case SUBMIT -> require(Status.DRAFT, Status.SUBMITTED);
            case APPROVE -> require(Status.SUBMITTED, Status.ACTIVE);
            case REJECT -> require(Status.SUBMITTED, Status.REJECTED);
            case SUSPEND -> require(Status.ACTIVE, Status.SUSPENDED);
            case RESUME -> require(Status.SUSPENDED, Status.ACTIVE);
        };
    }

    public static List<String> defaultScopes(Role role) {
        return switch (role) {
            case ADMIN -> List.of("payments:read", "payments:write", "payouts:write", "disputes:write", "webhooks:write", "reports:read", "sessions:manage");
            case PAYMENTS -> List.of("payments:read", "payments:write", "disputes:write", "reports:read");
            case READ_ONLY -> List.of("payments:read", "reports:read");
        };
    }

    private Status require(Status expected, Status next) {
        if (status != expected) throw new DomainException("invalid_merchant_status", "Merchant must be " + expected, 409);
        return next;
    }
}
