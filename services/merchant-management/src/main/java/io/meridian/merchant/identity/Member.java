package io.meridian.merchant.identity;

import io.meridian.merchant.domain.DomainException;
import io.meridian.merchant.merchant.Merchant;

import java.time.Instant;
import java.util.UUID;

public record Member(UUID id, String merchantId, UUID userId, String email, String displayName,
                     Merchant.Role role, Status status, Instant createdAt, Instant updatedAt) {
    public enum Status { INVITED, ACTIVE, REVOKED }
    public enum Purpose { INVITE, LOGIN }

    public void require(Purpose purpose) {
        if (purpose == Purpose.INVITE && status != Status.INVITED) {
            throw new DomainException("invalid_member_status", "Member is not awaiting invitation acceptance", 409);
        }
        if (purpose == Purpose.LOGIN && status != Status.ACTIVE) {
            throw new DomainException("invalid_member_status", "Member is not active", 409);
        }
    }
}
