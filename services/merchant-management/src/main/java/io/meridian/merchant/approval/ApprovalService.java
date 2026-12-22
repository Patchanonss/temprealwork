package io.meridian.merchant.approval;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.meridian.merchant.domain.DomainException;
import io.meridian.merchant.merchant.Merchant;
import io.meridian.merchant.merchant.MerchantService;
import io.meridian.merchant.operator.OperatorPrincipal;
import io.meridian.merchant.outbox.OutboxStore;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class ApprovalService {
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
    private final ApprovalStore store;
    private final MerchantService merchants;
    private final OutboxStore outbox;
    private final ObjectMapper json;
    private final TransactionTemplate tx;

    public ApprovalService(ApprovalStore store, MerchantService merchants, OutboxStore outbox,
                           ObjectMapper json, TransactionTemplate tx) {
        this.store = store;
        this.merchants = merchants;
        this.outbox = outbox;
        this.json = json;
        this.tx = tx;
    }

    public ApprovalRequest request(String merchantId, ApprovalRequest.ActionType actionType, String resourceType,
                                   String resourceId, Map<String, Object> payload, String reason,
                                   OperatorPrincipal actor) {
        if (actionType == null || resourceType == null || resourceType.isBlank()
                || resourceId == null || resourceId.isBlank() || reason == null || reason.isBlank() || reason.length() > 500) {
            throw new DomainException("invalid_approval_request", "Valid actionType, resourceType, resourceId and reason required", 400);
        }
        if (merchantId != null && !merchantId.isBlank()) {
            merchants.get(merchantId);
        }
        String encoded;
        try {
            encoded = json.writeValueAsString(payload == null ? Map.of() : payload);
        } catch (JsonProcessingException e) {
            throw new DomainException("invalid_payload", "Payload cannot be serialized", 400);
        }
        return tx.execute(t -> {
            ApprovalRequest created = store.insert(UUID.randomUUID(),
                    merchantId == null || merchantId.isBlank() ? null : merchantId,
                    actionType, resourceType.strip(), resourceId.strip(), encoded,
                    actor.actorId(), actor.role().name(), reason.strip());
            if (created.merchantId() != null) {
                outbox.append(created.merchantId(), "merchant.approval_requested", "APPROVAL", created.id().toString(),
                        actor.actorId(), actor.role().name(), Map.of(
                                "approvalId", created.id().toString(),
                                "actionType", created.actionType().name(),
                                "reason", created.reason()));
            }
            return created;
        });
    }

    public List<ApprovalRequest> list(ApprovalRequest.Status status, String merchantId, int limit) {
        if (limit < 1 || limit > 200) throw new DomainException("invalid_limit", "Limit must be 1 through 200", 400);
        return store.list(status, merchantId, limit);
    }

    public ApprovalRequest decide(UUID id, boolean approve, String decisionReason, OperatorPrincipal actor) {
        if (decisionReason == null || decisionReason.isBlank() || decisionReason.length() > 500) {
            throw new DomainException("invalid_reason", "Decision reason is required", 400);
        }
        return tx.execute(t -> {
            ApprovalRequest current = store.find(id, true)
                    .orElseThrow(() -> new DomainException("approval_not_found", "Approval request not found", 404));
            if (current.status() != ApprovalRequest.Status.PENDING) {
                throw new DomainException("approval_closed", "Approval request has already been decided", 409);
            }
            if (current.requestedBy().equals(actor.actorId())) {
                throw new DomainException("four_eyes_violation", "Requester cannot approve or reject their own request", 409);
            }
            ApprovalRequest.Status next = approve ? ApprovalRequest.Status.APPROVED : ApprovalRequest.Status.REJECTED;
            if (approve) {
                apply(current, decisionReason.strip(), actor);
            }
            ApprovalRequest decided = store.decide(id, next, actor.actorId(), actor.role().name(), decisionReason.strip());
            if (decided.merchantId() != null) {
                outbox.append(decided.merchantId(), "merchant.approval_decided", "APPROVAL", decided.id().toString(),
                        actor.actorId(), actor.role().name(), Map.of(
                                "approvalId", decided.id().toString(),
                                "actionType", decided.actionType().name(),
                                "status", next.name(),
                                "reason", decisionReason.strip()));
            }
            return decided;
        });
    }

    private void apply(ApprovalRequest req, String reason, OperatorPrincipal actor) {
        Map<String, Object> payload = decode(req.payloadJson());
        String merchantId = req.merchantId() != null ? req.merchantId() : req.resourceId();
        switch (req.actionType()) {
            case MERCHANT_APPROVE -> merchants.transition(merchantId, Merchant.Action.APPROVE, reason, actor);
            case MERCHANT_SUSPEND -> merchants.transition(merchantId, Merchant.Action.SUSPEND, reason, actor);
            case MERCHANT_RESUME -> merchants.transition(merchantId, Merchant.Action.RESUME, reason, actor);
            case MERCHANT_TIER_CHANGE -> {
                String tierValue = String.valueOf(payload.getOrDefault("riskTier", ""));
                if (tierValue.isBlank()) throw new DomainException("invalid_payload", "riskTier required for tier change", 400);
                merchants.updateProfile(merchantId, Merchant.RiskTier.valueOf(tierValue), null, null, reason, actor);
            }
            case KYC_OVERRIDE -> {
                Object overrideVal = payload.get("kycEnforcementOverride");
                Boolean flag = overrideVal instanceof Boolean b ? b : Boolean.FALSE;
                merchants.updateProfile(merchantId, null, null, flag, reason, actor);
            }
            case API_KEY_ADMIN_ISSUE -> {
                // Issuance returns one-time secrets and is recorded as pre-approved audit authorization.
            }
        }
    }

    private Map<String, Object> decode(String raw) {
        try {
            return raw == null || raw.isBlank() ? Map.of() : json.readValue(raw, MAP_TYPE);
        } catch (JsonProcessingException e) {
            return Map.of();
        }
    }
}
