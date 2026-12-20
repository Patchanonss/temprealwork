package io.meridian.financial.merchant;

import io.meridian.financial.domain.DomainException;

import java.time.Instant;

public record Merchant(String merchantId, String legalName, String country, Status status, Instant createdAt, Instant updatedAt) {
    public enum Status { DRAFT, SUBMITTED, ACTIVE, REJECTED, SUSPENDED }
    public enum Action { SUBMIT, APPROVE, REJECT, SUSPEND, RESUME }
    public enum Role { ADMIN, PAYMENTS, READ_ONLY }

    public Status transition(Action action) {
        return switch (action) {
            case SUBMIT -> require(Status.DRAFT, Status.SUBMITTED);
            case APPROVE -> require(Status.SUBMITTED, Status.ACTIVE);
            case REJECT -> require(Status.SUBMITTED, Status.REJECTED);
            case SUSPEND -> require(Status.ACTIVE, Status.SUSPENDED);
            case RESUME -> require(Status.SUSPENDED, Status.ACTIVE);
        };
    }

    private Status require(Status expected, Status next) {
        if (status != expected) throw new DomainException("invalid_merchant_status", "Merchant must be " + expected, 409);
        return next;
    }
}
