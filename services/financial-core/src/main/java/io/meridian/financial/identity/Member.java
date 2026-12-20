package io.meridian.financial.identity;

import io.meridian.financial.domain.DomainException;
import io.meridian.financial.merchant.Merchant;

import java.time.Instant;
import java.util.UUID;

public record Member(UUID id, String merchantId, UUID userId, String email, String displayName,
                     Merchant.Role role, Status status, Instant createdAt, Instant updatedAt) {
    public enum Status { INVITED, ACTIVE, REVOKED }
    public enum Purpose { INVITE, LOGIN }

    public void require(Purpose purpose) {
        Status expected = purpose == Purpose.INVITE ? Status.INVITED : Status.ACTIVE;
        if (status != expected) {
            throw new DomainException("invalid_member_status", "Member must be " + expected, 409);
        }
    }
}
