package io.meridian.settlement.reconciliation;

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
public class AdjustmentReconciliationController {
    public record ExceptionDetail(UUID id, String merchantId, String runReference, String paymentReference,
                                  String exceptionType, String currency, long expectedAmountMinor,
                                  long actualAmountMinor, long expectedFeeMinor, long actualFeeMinor,
                                  long feeDeltaMinor, String status, UUID adjustmentJournalId,
                                  String notes, Instant createdAt, Instant resolvedAt) {}
    public record AdjustmentJournal(UUID id, String merchantId, UUID exceptionId, String currency,
                                    String debitAccount, String creditAccount, long amountMinor,
                                    String reason, String status, String requestedBy, String decidedBy,
                                    String decisionReason, UUID journalEntryId, Instant createdAt, Instant decidedAt) {}
    public record CreateExceptionRequest(String runReference, String paymentReference, String exceptionType,
                                         String currency, long expectedAmountMinor, long actualAmountMinor,
                                         long expectedFeeMinor, long actualFeeMinor, String notes) {}
    public record CreateAdjustmentRequest(UUID exceptionId, String currency, String debitAccount,
                                          String creditAccount, long amountMinor, String reason) {}
    public record DecideRequest(String reason) {}

    private static final Set<String> EXCEPTION_TYPES = Set.of(
            "AMOUNT_MISMATCH", "FEE_MISMATCH", "MISSING_INTERNAL", "MISSING_PROVIDER", "DUPLICATE_REFERENCE");

    private final JdbcTemplate sql;
    private final OperationalLedger ledger;
    private final OutboxStore outbox;
    private final TransactionTemplate tx;

    private final RowMapper<ExceptionDetail> exceptionMapper = (rs, n) -> new ExceptionDetail(
            rs.getObject("id", UUID.class), rs.getString("merchant_id"), rs.getString("run_reference"),
            rs.getString("payment_reference"), rs.getString("exception_type"), rs.getString("currency").trim(),
            rs.getLong("expected_amount_minor"), rs.getLong("actual_amount_minor"),
            rs.getLong("expected_fee_minor"), rs.getLong("actual_fee_minor"), rs.getLong("fee_delta_minor"),
            rs.getString("status"), rs.getObject("adjustment_journal_id", UUID.class),
            rs.getString("notes"), rs.getTimestamp("created_at").toInstant(),
            rs.getTimestamp("resolved_at") == null ? null : rs.getTimestamp("resolved_at").toInstant());

    private final RowMapper<AdjustmentJournal> adjustmentMapper = (rs, n) -> new AdjustmentJournal(
            rs.getObject("id", UUID.class), rs.getString("merchant_id"), rs.getObject("exception_id", UUID.class),
            rs.getString("currency").trim(), rs.getString("debit_account"), rs.getString("credit_account"),
            rs.getLong("amount_minor"), rs.getString("reason"), rs.getString("status"),
            rs.getString("requested_by"), rs.getString("decided_by"), rs.getString("decision_reason"),
            rs.getObject("journal_entry_id", UUID.class), rs.getTimestamp("created_at").toInstant(),
            rs.getTimestamp("decided_at") == null ? null : rs.getTimestamp("decided_at").toInstant());

    public AdjustmentReconciliationController(JdbcTemplate sql, OperationalLedger ledger, OutboxStore outbox, TransactionTemplate tx) {
        this.sql = sql;
        this.ledger = ledger;
        this.outbox = outbox;
        this.tx = tx;
    }

    @PostMapping("/reconciliation-exceptions")
    @ResponseStatus(HttpStatus.CREATED)
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_FINANCE"})
    public ExceptionDetail createException(@PathVariable String merchantId, @RequestBody CreateExceptionRequest r) {
        if (r.runReference() == null || r.runReference().isBlank() || r.paymentReference() == null || r.paymentReference().isBlank()
                || r.exceptionType() == null || !EXCEPTION_TYPES.contains(r.exceptionType())
                || r.currency() == null || !r.currency().matches("[A-Z]{3}")
                || r.expectedAmountMinor() < 0 || r.actualAmountMinor() < 0
                || r.expectedFeeMinor() < 0 || r.actualFeeMinor() < 0) {
            throw new DomainException("invalid_exception", "Valid exception details and nonnegative amounts/fees required", 400);
        }
        return sql.queryForObject("""
                INSERT INTO recon_exception_detail(id, merchant_id, run_reference, payment_reference, exception_type,
                    currency, expected_amount_minor, actual_amount_minor, expected_fee_minor, actual_fee_minor,
                    status, notes)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'OPEN', ?) RETURNING *
                """, exceptionMapper, UUID.randomUUID(), merchantId, r.runReference().strip(),
                r.paymentReference().strip(), r.exceptionType(), r.currency(),
                r.expectedAmountMinor(), r.actualAmountMinor(), r.expectedFeeMinor(), r.actualFeeMinor(), r.notes());
    }

    @GetMapping("/reconciliation-exceptions")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_FINANCE", "OPS_READ_ONLY"})
    public List<ExceptionDetail> listExceptions(@PathVariable String merchantId,
                                                @RequestParam(defaultValue = "100") int limit) {
        return sql.query("SELECT * FROM recon_exception_detail WHERE merchant_id=? ORDER BY created_at DESC LIMIT ?",
                exceptionMapper, merchantId, Math.min(Math.max(limit, 1), 200));
    }

    @PostMapping("/adjustments")
    @ResponseStatus(HttpStatus.CREATED)
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_FINANCE"})
    public AdjustmentJournal requestAdjustment(@PathVariable String merchantId, @RequestBody CreateAdjustmentRequest r,
                                               HttpServletRequest http) {
        if (r.currency() == null || !r.currency().matches("[A-Z]{3}")
                || r.debitAccount() == null || r.debitAccount().isBlank()
                || r.creditAccount() == null || r.creditAccount().isBlank()
                || r.debitAccount().equals(r.creditAccount())
                || r.amountMinor() <= 0 || r.reason() == null || r.reason().isBlank()) {
            throw new DomainException("invalid_adjustment", "Distinct accounts, positive amountMinor and reason required", 400);
        }
        String actorId = actor(http);
        return tx.execute(t -> {
            if (r.exceptionId() != null) {
                var ex = sql.query("SELECT * FROM recon_exception_detail WHERE merchant_id=? AND id=? FOR UPDATE",
                        exceptionMapper, merchantId, r.exceptionId()).stream().findFirst()
                        .orElseThrow(() -> new DomainException("exception_not_found", "Reconciliation exception not found", 404));
                if ("RESOLVED".equals(ex.status())) {
                    throw new DomainException("exception_resolved", "Exception is already resolved", 409);
                }
                sql.update("UPDATE recon_exception_detail SET status='ADJUSTMENT_PENDING' WHERE id=?", r.exceptionId());
            }
            return sql.queryForObject("""
                    INSERT INTO adjustment_journal(id, merchant_id, exception_id, currency, debit_account, credit_account,
                        amount_minor, reason, status, requested_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', ?) RETURNING *
                    """, adjustmentMapper, UUID.randomUUID(), merchantId, r.exceptionId(), r.currency(),
                    r.debitAccount().strip(), r.creditAccount().strip(), r.amountMinor(), r.reason().strip(), actorId);
        });
    }

    @GetMapping("/adjustments")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_FINANCE", "OPS_READ_ONLY"})
    public List<AdjustmentJournal> listAdjustments(@PathVariable String merchantId,
                                                   @RequestParam(defaultValue = "100") int limit) {
        return sql.query("SELECT * FROM adjustment_journal WHERE merchant_id=? ORDER BY created_at DESC LIMIT ?",
                adjustmentMapper, merchantId, Math.min(Math.max(limit, 1), 200));
    }

    @PostMapping("/adjustments/{adjustmentId}/approve")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_FINANCE"})
    public AdjustmentJournal approveAdjustment(@PathVariable String merchantId, @PathVariable UUID adjustmentId,
                                               @RequestBody DecideRequest r, HttpServletRequest http) {
        if (r.reason() == null || r.reason().isBlank()) {
            throw new DomainException("invalid_reason", "Approval reason required", 400);
        }
        String actorId = actor(http);
        return tx.execute(t -> {
            AdjustmentJournal adj = findAdjustment(merchantId, adjustmentId, true);
            if (!"PENDING".equals(adj.status())) {
                throw new DomainException("adjustment_closed", "Adjustment already decided", 409);
            }
            if (adj.requestedBy().equals(actorId)) {
                throw new DomainException("four_eyes_violation", "Requester cannot approve their own adjustment journal", 409);
            }
            ledger.lockFunds(merchantId, adj.currency());
            UUID journalId = ledger.post(merchantId, "ADJUSTMENT", adjustmentId.toString(), adj.currency(),
                    "Compensating adjustment: " + adj.reason(),
                    List.of(
                            new OperationalLedger.Posting(adj.debitAccount(), OperationalLedger.Side.DEBIT, adj.amountMinor()),
                            new OperationalLedger.Posting(adj.creditAccount(), OperationalLedger.Side.CREDIT, adj.amountMinor())));
            AdjustmentJournal approved = sql.queryForObject("""
                    UPDATE adjustment_journal SET status='APPROVED', decided_by=?, decision_reason=?,
                        journal_entry_id=?, decided_at=now() WHERE id=? RETURNING *
                    """, adjustmentMapper, actorId, r.reason().strip(), journalId, adjustmentId);
            if (adj.exceptionId() != null) {
                sql.update("""
                        UPDATE recon_exception_detail SET status='RESOLVED', adjustment_journal_id=?, resolved_at=now()
                        WHERE id=?
                        """, journalId, adj.exceptionId());
            }
            outbox.append(merchantId, "settlement.adjustment_posted", "SETTLEMENT", adjustmentId.toString(), adj.currency(), Map.of(
                    "amountMinor", adj.amountMinor(), "status", "APPROVED"));
            return approved;
        });
    }

    @PostMapping("/adjustments/{adjustmentId}/reject")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_FINANCE"})
    public AdjustmentJournal rejectAdjustment(@PathVariable String merchantId, @PathVariable UUID adjustmentId,
                                              @RequestBody DecideRequest r, HttpServletRequest http) {
        if (r.reason() == null || r.reason().isBlank()) {
            throw new DomainException("invalid_reason", "Rejection reason required", 400);
        }
        String actorId = actor(http);
        return tx.execute(t -> {
            AdjustmentJournal adj = findAdjustment(merchantId, adjustmentId, true);
            if (!"PENDING".equals(adj.status())) {
                throw new DomainException("adjustment_closed", "Adjustment already decided", 409);
            }
            if (adj.requestedBy().equals(actorId)) {
                throw new DomainException("four_eyes_violation", "Requester cannot reject their own adjustment journal", 409);
            }
            AdjustmentJournal rejected = sql.queryForObject("""
                    UPDATE adjustment_journal SET status='REJECTED', decided_by=?, decision_reason=?, decided_at=now()
                    WHERE id=? RETURNING *
                    """, adjustmentMapper, actorId, r.reason().strip(), adjustmentId);
            if (adj.exceptionId() != null) {
                sql.update("UPDATE recon_exception_detail SET status='OPEN' WHERE id=?", adj.exceptionId());
            }
            return rejected;
        });
    }

    private AdjustmentJournal findAdjustment(String merchantId, UUID id, boolean lock) {
        return sql.query("SELECT * FROM adjustment_journal WHERE merchant_id=? AND id=?" + (lock ? " FOR UPDATE" : ""),
                adjustmentMapper, merchantId, id).stream().findFirst()
                .orElseThrow(() -> new DomainException("adjustment_not_found", "Adjustment journal not found", 404));
    }

    private static String actor(HttpServletRequest http) {
        OperatorPrincipal p = (OperatorPrincipal) http.getAttribute(OperatorPrincipal.REQUEST_ATTRIBUTE);
        return p == null ? "unknown" : p.actorId();
    }
}
