package io.meridian.financial.movement;

import io.meridian.financial.domain.DomainException;

import java.time.Instant;
import java.util.UUID;

public record Movement(UUID id, String merchantId, Type type, Status status, UUID paymentId, UUID beneficiaryId,
                       String currency, long amountMinor, long feeMinor, String scenario, Instant createdAt) {
    public enum Type { REFUND, SETTLEMENT, PAYOUT }
    public enum Status { REQUESTED, APPROVED, PENDING, COMPLETED, DECLINED, REJECTED }

    public Movement {
        if (amountMinor <= 0 || feeMinor < 0 || feeMinor > amountMinor) {
            throw new IllegalArgumentException("Invalid movement amount");
        }
    }

    public Status approve() {
        requirePayout();
        if (status == Status.APPROVED) return status;
        if (status != Status.REQUESTED) throw invalidStatus();
        return Status.APPROVED;
    }

    public Status reject() {
        requirePayout();
        if (status == Status.REJECTED) return status;
        if (status != Status.REQUESTED && status != Status.APPROVED) throw invalidStatus();
        return Status.REJECTED;
    }

    public Status execute() {
        requirePayout();
        if (status == Status.PENDING || status == Status.COMPLETED || status == Status.DECLINED) return status;
        if (status != Status.APPROVED) throw invalidStatus();
        return Status.PENDING;
    }

    private void requirePayout() {
        if (type != Type.PAYOUT) throw new DomainException("payout_not_found", "Payout not found", 404);
    }

    private DomainException invalidStatus() {
        return new DomainException("invalid_movement_status", "Operation is invalid in " + status, 409);
    }
}
