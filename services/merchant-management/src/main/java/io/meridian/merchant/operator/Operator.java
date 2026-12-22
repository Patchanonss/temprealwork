package io.meridian.merchant.operator;

import java.time.Instant;
import java.util.UUID;

public record Operator(UUID id, String email, String displayName, Role role, boolean active,
                       Instant createdAt, Instant updatedAt) {
    public enum Role {
        OPS_ADMIN,
        OPS_RISK,
        OPS_FINANCE,
        OPS_SUPPORT,
        OPS_READ_ONLY
    }
}
