package io.meridian.merchant.approval;

import java.time.Instant;
import java.util.UUID;

public record ApprovalRequest(UUID id, String merchantId, ActionType actionType, String resourceType,
                              String resourceId, String payloadJson, Status status, String requestedBy,
                              String requestedRole, String reason, String decidedBy, String decidedRole,
                              String decisionReason, Instant createdAt, Instant decidedAt) {
    public enum ActionType {
        MERCHANT_APPROVE,
        MERCHANT_SUSPEND,
        MERCHANT_RESUME,
        MERCHANT_TIER_CHANGE,
        API_KEY_ADMIN_ISSUE,
        KYC_OVERRIDE
    }

    public enum Status {
        PENDING,
        APPROVED,
        REJECTED,
        CANCELED
    }
}
