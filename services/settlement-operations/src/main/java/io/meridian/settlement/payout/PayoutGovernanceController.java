package io.meridian.settlement.payout;

import io.meridian.settlement.auth.OperatorPrincipal;
import io.meridian.settlement.auth.OpsAccess;
import io.meridian.settlement.domain.DomainException;
import io.meridian.settlement.ledger.OperationalLedger;
import io.meridian.settlement.outbox.OutboxStore;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.DependsOn;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.*;

@RestController
@RequestMapping("/ops/v1/merchants/{merchantId}")
@DependsOn("schemaMigrator")
public class PayoutGovernanceController {
    public record Policy(String merchantId, String currency, long autoApproveThresholdMinor,
                         long fourEyesThresholdMinor, String updatedBy, Instant updatedAt) {}
    public record Payout(UUID id, String merchantId, String idempotencyKey, String beneficiaryRef,
                         String currency, long amountMinor, String status, boolean requiresFourEyes,
                         boolean autoApproved, String requestedBy, String approvedBy, String rejectedBy,
                         String decisionReason, UUID journalEntryId, Instant createdAt,
                         Instant decidedAt, Instant executedAt) {}
    public record Audit(UUID id, UUID payoutId, String action, String previousStatus, String nextStatus,
                        String actorId, String reason, Instant createdAt) {}
    public record PolicyRequest(String currency, long autoApproveThresholdMinor, long fourEyesThresholdMinor) {}
    public record CreatePayoutRequest(String beneficiaryRef, String currency, long amountMinor, String reason) {}
    public record DecisionRequest(String reason) {}

    private final JdbcTemplate sql;
    private final OperationalLedger ledger;
    private final OutboxStore outbox;
    private final TransactionTemplate tx;

    private final RowMapper<Policy> policyMapper = (rs, n) -> new Policy(
            rs.getString("merchant_id"), rs.getString("currency").trim(),
            rs.getLong("auto_approve_threshold_minor"), rs.getLong("four_eyes_threshold_minor"),
            rs.getString("updated_by"), rs.getTimestamp("updated_at").toInstant());

    private final RowMapper<Payout> payoutMapper = (rs, n) -> new Payout(
            rs.getObject("id", UUID.class), rs.getString("merchant_id"), rs.getString("idempotency_key"),
            rs.getString("beneficiary_ref"), rs.getString("currency").trim(), rs.getLong("amount_minor"),
            rs.getString("status"), rs.getBoolean("requires_four_eyes"), rs.getBoolean("auto_approved"),
            rs.getString("requested_by"), rs.getString("approved_by"), rs.getString("rejected_by"),
            rs.getString("decision_reason"), rs.getObject("journal_entry_id", UUID.class),
            rs.getTimestamp("created_at").toInstant(),
            rs.getTimestamp("decided_at") == null ? null : rs.getTimestamp("decided_at").toInstant(),
            rs.getTimestamp("executed_at") == null ? null : rs.getTimestamp("executed_at").toInstant());

    public PayoutGovernanceController(JdbcTemplate sql, OperationalLedger ledger, OutboxStore outbox, TransactionTemplate tx) {
        this.sql = sql;
        this.ledger = ledger;
        this.outbox = outbox;
        this.tx = tx;
    }

    @GetMapping("/payout-policy")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_FINANCE", "OPS_READ_ONLY"})
    public Policy getPolicy(@PathVariable String merchantId, @RequestParam String currency) {
        return sql.query("SELECT * FROM payout_policy WHERE merchant_id=? AND currency=?", policyMapper, merchantId, currency)
                .stream().findFirst().orElseThrow(() -> new DomainException("payout_policy_not_found", "Payout policy not found", 404));
    }

    @PutMapping("/payout-policy")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_FINANCE"})
    public Policy savePolicy(@PathVariable String merchantId, @RequestBody PolicyRequest r, HttpServletRequest http) {
        if (r.currency() == null || !r.currency().matches("[A-Z]{3}") || r.autoApproveThresholdMinor() < 0
                || r.fourEyesThresholdMinor() < r.autoApproveThresholdMinor()) {
            throw new DomainException("invalid_payout_policy", "Valid currency and thresholds (fourEyes >= autoApprove) required", 400);
        }
        return sql.queryForObject("""
                INSERT INTO payout_policy(merchant_id, currency, auto_approve_threshold_minor, four_eyes_threshold_minor, updated_by, updated_at)
                VALUES (?, ?, ?, ?, ?, now())
                ON CONFLICT(merchant_id, currency) DO UPDATE SET
                    auto_approve_threshold_minor=EXCLUDED.auto_approve_threshold_minor,
                    four_eyes_threshold_minor=EXCLUDED.four_eyes_threshold_minor,
                    updated_by=EXCLUDED.updated_by,
                    updated_at=now()
                RETURNING *
                """, policyMapper, merchantId, r.currency(), r.autoApproveThresholdMinor(), r.fourEyesThresholdMinor(), actor(http));
    }

    @PostMapping("/payout-governance")
    @ResponseStatus(HttpStatus.CREATED)
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_FINANCE"})
    public Payout create(@PathVariable String merchantId, @RequestHeader("Idempotency-Key") String key,
                         @RequestBody CreatePayoutRequest r, HttpServletRequest http) {
        if (key == null || key.isBlank() || r.beneficiaryRef() == null || r.beneficiaryRef().isBlank()
                || r.currency() == null || !r.currency().matches("[A-Z]{3}") || r.amountMinor() <= 0) {
            throw new DomainException("invalid_payout", "Valid key, beneficiaryRef, currency and positive amountMinor required", 400);
        }
        String actorId = actor(http);
        return tx.execute(t -> {
            ledger.lockFunds(merchantId, r.currency());
            var existing = sql.query("SELECT * FROM governed_payout WHERE merchant_id=? AND idempotency_key=?",
                    payoutMapper, merchantId, key).stream().findFirst();
            if (existing.isPresent()) return existing.get();

            ledger.balance(merchantId, r.currency()).requireAvailable(r.amountMinor());
            Optional<Policy> policy = sql.query("SELECT * FROM payout_policy WHERE merchant_id=? AND currency=?",
                    policyMapper, merchantId, r.currency()).stream().findFirst();
            boolean autoApprove = policy.map(p -> r.amountMinor() <= p.autoApproveThresholdMinor()).orElse(false);
            boolean fourEyes = policy.map(p -> r.amountMinor() > p.fourEyesThresholdMinor()).orElse(true);

            UUID id = UUID.randomUUID();
            String status = autoApprove ? "APPROVED" : "PENDING_APPROVAL";
            Payout created = sql.queryForObject("""
                    INSERT INTO governed_payout(id, merchant_id, idempotency_key, beneficiary_ref, currency, amount_minor,
                        status, requires_four_eyes, auto_approved, requested_by, approved_by, decision_reason, decided_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CASE WHEN ? THEN now() ELSE NULL END)
                    RETURNING *
                    """, payoutMapper, id, merchantId, key, r.beneficiaryRef().strip(), r.currency(), r.amountMinor(),
                    status, fourEyes, autoApprove, actorId,
                    autoApprove ? "auto-approval-policy" : null,
                    autoApprove ? "Within auto-approve threshold" : r.reason(),
                    autoApprove);

            audit(id, "REQUESTED", null, "PENDING_APPROVAL", actorId, r.reason());
            if (autoApprove) {
                audit(id, "AUTO_APPROVED", "PENDING_APPROVAL", "APPROVED", "auto-approval-policy", "Within threshold");
            }
            outbox.append(merchantId, "payout.requested", "PAYOUT", id.toString(), r.currency(), Map.of(
                    "amountMinor", r.amountMinor(), "status", status));
            return created;
        });
    }

    @GetMapping("/payout-governance")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_FINANCE", "OPS_READ_ONLY"})
    public List<Payout> list(@PathVariable String merchantId, @RequestParam(defaultValue = "100") int limit) {
        return sql.query("SELECT * FROM governed_payout WHERE merchant_id=? ORDER BY created_at DESC LIMIT ?",
                payoutMapper, merchantId, Math.min(Math.max(limit, 1), 200));
    }

    @PostMapping("/payout-governance/{payoutId}/approve")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_FINANCE"})
    public Payout approve(@PathVariable String merchantId, @PathVariable UUID payoutId,
                          @RequestBody DecisionRequest r, HttpServletRequest http) {
        String actorId = actor(http);
        return tx.execute(t -> {
            Payout current = find(merchantId, payoutId, true);
            if ("APPROVED".equals(current.status())) return current;
            if (!"PENDING_APPROVAL".equals(current.status())) {
                throw new DomainException("invalid_payout_status", "Payout is not awaiting approval", 409);
            }
            if (current.requiresFourEyes() && current.requestedBy().equals(actorId)) {
                throw new DomainException("four_eyes_violation", "Payout above threshold requires a second operator", 409);
            }
            Payout updated = sql.queryForObject("""
                    UPDATE governed_payout SET status='APPROVED', approved_by=?, decision_reason=?, decided_at=now()
                    WHERE id=? RETURNING *
                    """, payoutMapper, actorId, r.reason(), payoutId);
            audit(payoutId, "APPROVED", current.status(), "APPROVED", actorId, r.reason());
            outbox.append(merchantId, "payout.approved", "PAYOUT", payoutId.toString(), current.currency(), Map.of(
                    "amountMinor", current.amountMinor(), "status", "APPROVED"));
            return updated;
        });
    }

    @PostMapping("/payout-governance/{payoutId}/reject")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_FINANCE"})
    public Payout reject(@PathVariable String merchantId, @PathVariable UUID payoutId,
                         @RequestBody DecisionRequest r, HttpServletRequest http) {
        String actorId = actor(http);
        return tx.execute(t -> {
            Payout current = find(merchantId, payoutId, true);
            if ("REJECTED".equals(current.status())) return current;
            if (!"PENDING_APPROVAL".equals(current.status()) && !"APPROVED".equals(current.status())) {
                throw new DomainException("invalid_payout_status", "Payout cannot be rejected in " + current.status(), 409);
            }
            Payout updated = sql.queryForObject("""
                    UPDATE governed_payout SET status='REJECTED', rejected_by=?, decision_reason=?, decided_at=now()
                    WHERE id=? RETURNING *
                    """, payoutMapper, actorId, r.reason(), payoutId);
            audit(payoutId, "REJECTED", current.status(), "REJECTED", actorId, r.reason());
            outbox.append(merchantId, "payout.rejected", "PAYOUT", payoutId.toString(), current.currency(), Map.of(
                    "amountMinor", current.amountMinor(), "status", "REJECTED"));
            return updated;
        });
    }

    @PostMapping("/payout-governance/{payoutId}/execute")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_FINANCE"})
    public Payout execute(@PathVariable String merchantId, @PathVariable UUID payoutId, HttpServletRequest http) {
        String actorId = actor(http);
        return tx.execute(t -> {
            Payout ref = find(merchantId, payoutId, false);
            ledger.lockFunds(merchantId, ref.currency());
            Payout current = find(merchantId, payoutId, true);
            if ("EXECUTED".equals(current.status())) return current;
            if (!"APPROVED".equals(current.status())) {
                throw new DomainException("invalid_payout_status", "Only APPROVED payouts can be executed", 409);
            }
            ledger.balance(merchantId, current.currency()).requireAvailable(current.amountMinor());
            UUID journalId = ledger.post(merchantId, "PAYOUT", payoutId.toString(), current.currency(),
                    "Governed payout executed to " + current.beneficiaryRef(),
                    List.of(
                            new OperationalLedger.Posting(OperationalLedger.available(merchantId),
                                    OperationalLedger.Side.DEBIT, current.amountMinor()),
                            new OperationalLedger.Posting(OperationalLedger.CASH,
                                    OperationalLedger.Side.CREDIT, current.amountMinor())));
            Payout executed = sql.queryForObject("""
                    UPDATE governed_payout SET status='EXECUTED', journal_entry_id=?, executed_at=now()
                    WHERE id=? RETURNING *
                    """, payoutMapper, journalId, payoutId);
            audit(payoutId, "EXECUTED", "APPROVED", "EXECUTED", actorId, "Funds disbursed");
            outbox.append(merchantId, "payout.executed", "PAYOUT", payoutId.toString(), current.currency(), Map.of(
                    "amountMinor", current.amountMinor(), "status", "EXECUTED"));
            return executed;
        });
    }

    @GetMapping("/payout-governance/{payoutId}/audit")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_FINANCE", "OPS_RISK", "OPS_READ_ONLY"})
    public List<Audit> auditHistory(@PathVariable String merchantId, @PathVariable UUID payoutId) {
        find(merchantId, payoutId, false);
        return sql.query("SELECT * FROM payout_audit WHERE payout_id=? ORDER BY created_at, id",
                (rs, n) -> new Audit(rs.getObject("id", UUID.class), rs.getObject("payout_id", UUID.class),
                        rs.getString("action"), rs.getString("previous_status"), rs.getString("next_status"),
                        rs.getString("actor_id"), rs.getString("reason"),
                        rs.getTimestamp("created_at").toInstant()), payoutId);
    }

    private Payout find(String merchantId, UUID id, boolean lock) {
        return sql.query("SELECT * FROM governed_payout WHERE merchant_id=? AND id=?" + (lock ? " FOR UPDATE" : ""),
                payoutMapper, merchantId, id).stream().findFirst()
                .orElseThrow(() -> new DomainException("payout_not_found", "Governed payout not found", 404));
    }

    private void audit(UUID payoutId, String action, String prev, String next, String actorId, String reason) {
        sql.update("INSERT INTO payout_audit(id, payout_id, action, previous_status, next_status, actor_id, reason) VALUES (?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), payoutId, action, prev, next, actorId, reason);
    }

    private static String actor(HttpServletRequest http) {
        OperatorPrincipal p = (OperatorPrincipal) http.getAttribute(OperatorPrincipal.REQUEST_ATTRIBUTE);
        return p == null ? "unknown" : p.actorId();
    }
}
