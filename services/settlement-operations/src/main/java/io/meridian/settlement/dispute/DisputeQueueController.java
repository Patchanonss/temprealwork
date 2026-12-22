package io.meridian.settlement.dispute;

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

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

@RestController
@DependsOn("schemaMigrator")
public class DisputeQueueController {
    public record DisputeCase(UUID id, String merchantId, UUID paymentId, String providerReference, String currency,
                              long amountMinor, String reason, String status, Instant deadline,
                              UUID journalEntryId, UUID reversalJournalId, Instant createdAt, Instant updatedAt) {}
    public record ChecklistItem(UUID caseId, String itemKey, String label, boolean required, boolean submitted,
                                String evidenceRef, String submittedBy, Instant submittedAt) {}
    public record QueueEntry(DisputeCase dispute, long hoursRemaining, boolean overdue,
                             int requiredCount, int submittedCount, boolean checklistComplete) {}
    public record OpenCaseRequest(UUID paymentId, String providerReference, String currency,
                                  long amountMinor, String reason, Instant deadline) {}
    public record SubmitItemRequest(String evidenceRef) {}
    public record ResolveRequest(String outcome, String reason) {}

    private static final List<Map.Entry<String, String>> DEFAULT_CHECKLIST = List.of(
            Map.entry("ORDER_INVOICE", "Customer invoice / order receipt"),
            Map.entry("DELIVERY_PROOF", "Fulfillment or delivery confirmation"),
            Map.entry("CUSTOMER_COMMS", "Customer correspondence or terms acceptance"));

    private final JdbcTemplate sql;
    private final OperationalLedger ledger;
    private final OutboxStore outbox;
    private final TransactionTemplate tx;

    private final RowMapper<DisputeCase> caseMapper = (rs, n) -> new DisputeCase(
            rs.getObject("id", UUID.class), rs.getString("merchant_id"), rs.getObject("payment_id", UUID.class),
            rs.getString("provider_reference"), rs.getString("currency").trim(), rs.getLong("amount_minor"),
            rs.getString("reason"), rs.getString("status"), rs.getTimestamp("deadline").toInstant(),
            rs.getObject("journal_entry_id", UUID.class), rs.getObject("reversal_journal_id", UUID.class),
            rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant());

    private final RowMapper<ChecklistItem> itemMapper = (rs, n) -> new ChecklistItem(
            rs.getObject("case_id", UUID.class), rs.getString("item_key"), rs.getString("label"),
            rs.getBoolean("required"), rs.getBoolean("submitted"), rs.getString("evidence_ref"),
            rs.getString("submitted_by"),
            rs.getTimestamp("submitted_at") == null ? null : rs.getTimestamp("submitted_at").toInstant());

    public DisputeQueueController(JdbcTemplate sql, OperationalLedger ledger, OutboxStore outbox, TransactionTemplate tx) {
        this.sql = sql;
        this.ledger = ledger;
        this.outbox = outbox;
        this.tx = tx;
    }

    @GetMapping("/ops/v1/disputes/deadline-queue")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_RISK", "OPS_FINANCE", "OPS_SUPPORT", "OPS_READ_ONLY"})
    public List<QueueEntry> deadlineQueue(@RequestParam(required = false) Integer dueWithinHours,
                                          @RequestParam(defaultValue = "OPEN") String status,
                                          @RequestParam(defaultValue = "100") int limit) {
        List<DisputeCase> cases;
        if (dueWithinHours != null && dueWithinHours > 0) {
            Instant cutoff = Instant.now().plus(Duration.ofHours(dueWithinHours));
            cases = sql.query("""
                    SELECT * FROM dispute_case WHERE status=? AND deadline <= ?
                    ORDER BY deadline ASC, id LIMIT ?
                    """, caseMapper, status, Timestamp.from(cutoff), Math.min(Math.max(limit, 1), 200));
        } else {
            cases = sql.query("""
                    SELECT * FROM dispute_case WHERE status=?
                    ORDER BY deadline ASC, id LIMIT ?
                    """, caseMapper, status, Math.min(Math.max(limit, 1), 200));
        }
        Instant now = Instant.now();
        List<QueueEntry> queue = new ArrayList<>(cases.size());
        for (DisputeCase c : cases) {
            List<ChecklistItem> items = checklistItems(c.id());
            int requiredCount = (int) items.stream().filter(ChecklistItem::required).count();
            int submittedCount = (int) items.stream().filter(i -> i.required() && i.submitted()).count();
            long hoursRemaining = Duration.between(now, c.deadline()).toHours();
            queue.add(new QueueEntry(c, hoursRemaining, !c.deadline().isAfter(now),
                    requiredCount, submittedCount, requiredCount == submittedCount));
        }
        return queue;
    }

    @PostMapping("/ops/v1/merchants/{merchantId}/dispute-cases")
    @ResponseStatus(HttpStatus.CREATED)
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_RISK", "OPS_FINANCE"})
    public DisputeCase open(@PathVariable String merchantId, @RequestBody OpenCaseRequest r) {
        if (r.paymentId() == null || r.providerReference() == null || r.providerReference().isBlank()
                || r.currency() == null || !r.currency().matches("[A-Z]{3}") || r.amountMinor() <= 0
                || r.reason() == null || r.reason().isBlank() || r.deadline() == null) {
            throw new DomainException("invalid_dispute", "Valid paymentId, reference, currency, amount, reason and deadline required", 400);
        }
        return tx.execute(t -> {
            ledger.lockFunds(merchantId, r.currency());
            var existing = sql.query("SELECT * FROM dispute_case WHERE merchant_id=? AND provider_reference=?",
                    caseMapper, merchantId, r.providerReference().strip()).stream().findFirst();
            if (existing.isPresent()) return existing.get();

            UUID id = UUID.randomUUID();
            UUID journalId = ledger.post(merchantId, "DISPUTE", id.toString(), r.currency(),
                    "Dispute chargeback opened: " + r.providerReference().strip(),
                    List.of(
                            new OperationalLedger.Posting(OperationalLedger.disputeDebt(merchantId),
                                    OperationalLedger.Side.DEBIT, r.amountMinor()),
                            new OperationalLedger.Posting(OperationalLedger.CASH,
                                    OperationalLedger.Side.CREDIT, r.amountMinor())));
            DisputeCase created = sql.queryForObject("""
                    INSERT INTO dispute_case(id, merchant_id, payment_id, provider_reference, currency, amount_minor,
                        reason, status, deadline, journal_entry_id)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 'OPEN', ?, ?) RETURNING *
                    """, caseMapper, id, merchantId, r.paymentId(), r.providerReference().strip(),
                    r.currency(), r.amountMinor(), r.reason().strip(), Timestamp.from(r.deadline()), journalId);
            for (var entry : DEFAULT_CHECKLIST) {
                sql.update("""
                        INSERT INTO dispute_checklist_item(case_id, item_key, label, required, submitted)
                        VALUES (?, ?, ?, TRUE, FALSE)
                        """, id, entry.getKey(), entry.getValue());
            }
            outbox.append(merchantId, "dispute.case_opened", "DISPUTE", id.toString(), r.currency(), Map.of(
                    "disputeId", id.toString(), "amountMinor", r.amountMinor(), "status", "OPEN"));
            return created;
        });
    }

    @GetMapping("/ops/v1/merchants/{merchantId}/dispute-cases/{caseId}/checklist")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_RISK", "OPS_FINANCE", "OPS_SUPPORT", "OPS_READ_ONLY"})
    public List<ChecklistItem> checklist(@PathVariable String merchantId, @PathVariable UUID caseId) {
        find(merchantId, caseId, false);
        return checklistItems(caseId);
    }

    @PatchMapping("/ops/v1/merchants/{merchantId}/dispute-cases/{caseId}/checklist/{itemKey}")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_RISK", "OPS_FINANCE", "OPS_SUPPORT"})
    public ChecklistItem submitChecklistItem(@PathVariable String merchantId, @PathVariable UUID caseId,
                                             @PathVariable String itemKey, @RequestBody SubmitItemRequest r,
                                             HttpServletRequest http) {
        if (r.evidenceRef() == null || r.evidenceRef().isBlank()) {
            throw new DomainException("invalid_evidence", "evidenceRef required", 400);
        }
        find(merchantId, caseId, false);
        int updated = sql.update("""
                UPDATE dispute_checklist_item SET submitted=TRUE, evidence_ref=?, submitted_by=?, submitted_at=now()
                WHERE case_id=? AND item_key=?
                """, r.evidenceRef().strip(), actor(http), caseId, itemKey.toUpperCase(Locale.ROOT));
        if (updated == 0) throw new DomainException("checklist_item_not_found", "Checklist item not found", 404);
        return sql.queryForObject("SELECT * FROM dispute_checklist_item WHERE case_id=? AND item_key=?",
                itemMapper, caseId, itemKey.toUpperCase(Locale.ROOT));
    }

    @PostMapping("/ops/v1/merchants/{merchantId}/dispute-cases/{caseId}/represent")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_RISK", "OPS_FINANCE"})
    public DisputeCase represent(@PathVariable String merchantId, @PathVariable UUID caseId) {
        return tx.execute(t -> {
            DisputeCase c = find(merchantId, caseId, true);
            if ("REPRESENTED".equals(c.status())) return c;
            if (!"OPEN".equals(c.status()) && !"EVIDENCE_SUBMITTED".equals(c.status())) {
                throw new DomainException("invalid_dispute_status", "Cannot represent dispute in " + c.status(), 409);
            }
            if (!c.deadline().isAfter(Instant.now())) {
                throw new DomainException("evidence_deadline_passed", "Dispute deadline has passed", 409);
            }
            long incomplete = sql.queryForObject("""
                    SELECT count(*) FROM dispute_checklist_item WHERE case_id=? AND required=TRUE AND submitted=FALSE
                    """, Long.class, caseId);
            if (incomplete > 0) {
                throw new DomainException("checklist_incomplete", incomplete + " required evidence items remain unsubmitted", 409);
            }
            DisputeCase updated = sql.queryForObject("""
                    UPDATE dispute_case SET status='REPRESENTED', updated_at=now() WHERE id=? RETURNING *
                    """, caseMapper, caseId);
            outbox.append(merchantId, "dispute.represented", "DISPUTE", caseId.toString(), c.currency(), Map.of(
                    "disputeId", caseId.toString(), "amountMinor", c.amountMinor(), "status", "REPRESENTED"));
            return updated;
        });
    }

    @PostMapping("/ops/v1/merchants/{merchantId}/dispute-cases/{caseId}/resolve")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_RISK", "OPS_FINANCE"})
    public DisputeCase resolve(@PathVariable String merchantId, @PathVariable UUID caseId, @RequestBody ResolveRequest r) {
        if (r.outcome() == null || !Set.of("WON", "LOST").contains(r.outcome())) {
            throw new DomainException("invalid_outcome", "Outcome must be WON or LOST", 400);
        }
        return tx.execute(t -> {
            DisputeCase c = find(merchantId, caseId, true);
            if ("WON".equals(c.status()) || "LOST".equals(c.status())) return c;
            UUID reversalId = null;
            if ("WON".equals(r.outcome())) {
                ledger.lockFunds(merchantId, c.currency());
                reversalId = ledger.post(merchantId, "DISPUTE", caseId.toString(), c.currency(),
                        "Dispute won reversal: " + c.providerReference(),
                        List.of(
                                new OperationalLedger.Posting(OperationalLedger.CASH,
                                        OperationalLedger.Side.DEBIT, c.amountMinor()),
                                new OperationalLedger.Posting(OperationalLedger.disputeDebt(merchantId),
                                        OperationalLedger.Side.CREDIT, c.amountMinor())));
            }
            DisputeCase updated = sql.queryForObject("""
                    UPDATE dispute_case SET status=?, reversal_journal_id=?, updated_at=now() WHERE id=? RETURNING *
                    """, caseMapper, r.outcome(), reversalId, caseId);
            outbox.append(merchantId, "dispute." + r.outcome().toLowerCase(Locale.ROOT), "DISPUTE", caseId.toString(), c.currency(), Map.of(
                    "disputeId", caseId.toString(), "amountMinor", c.amountMinor(), "status", r.outcome()));
            return updated;
        });
    }

    private DisputeCase find(String merchantId, UUID caseId, boolean lock) {
        return sql.query("SELECT * FROM dispute_case WHERE merchant_id=? AND id=?" + (lock ? " FOR UPDATE" : ""),
                caseMapper, merchantId, caseId).stream().findFirst()
                .orElseThrow(() -> new DomainException("dispute_not_found", "Dispute case not found", 404));
    }

    private List<ChecklistItem> checklistItems(UUID caseId) {
        return sql.query("SELECT * FROM dispute_checklist_item WHERE case_id=? ORDER BY item_key", itemMapper, caseId);
    }

    private static String actor(HttpServletRequest http) {
        OperatorPrincipal p = (OperatorPrincipal) http.getAttribute(OperatorPrincipal.REQUEST_ATTRIBUTE);
        return p == null ? "unknown" : p.actorId();
    }
}
