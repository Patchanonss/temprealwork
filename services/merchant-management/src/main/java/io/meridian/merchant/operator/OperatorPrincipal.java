package io.meridian.merchant.operator;

import java.util.UUID;

public record OperatorPrincipal(String actorId, String email, Operator.Role role, boolean legacySecret, UUID sessionId) {
    public static final String REQUEST_ATTRIBUTE = "meridian.operator.principal";

    public boolean hasAny(Operator.Role... allowed) {
        if (allowed == null || allowed.length == 0) return true;
        for (Operator.Role candidate : allowed) {
            if (role == candidate) return true;
        }
        return false;
    }
}
