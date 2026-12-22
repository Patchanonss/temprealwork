package io.meridian.settlement.ledger;

import io.meridian.settlement.domain.DomainException;
import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigInteger;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Repository
@DependsOn("schemaMigrator")
public class OperationalLedger {
    public static final String RECEIVABLE = "PROCESSOR_RECEIVABLE";
    public static final String CASH = "CASH_AT_BANK";
    public static final String INTERCHANGE_REVENUE = "INTERCHANGE_FEE_REVENUE";
    public static final String PROCESSING_REVENUE = "PROCESSING_FEE_REVENUE";

    public enum Side { DEBIT, CREDIT }
    public record Posting(String account, Side side, long amountMinor) {
        public Posting {
            if (account == null || account.isBlank() || side == null || amountMinor <= 0) {
                throw new DomainException("invalid_posting", "Valid account, side and positive amountMinor required", 400);
            }
        }
    }
    public record JournalEntry(UUID id, String merchantId, String referenceType, String referenceId,
                               String currency, String description, List<Posting> postings, Instant createdAt) {}
    public record ExtendedBalance(String currency, BigInteger pendingMinor, BigInteger availableMinor,
                                  BigInteger reservedMinor, BigInteger heldMinor, BigInteger outstandingDisputeDebtMinor) {
        public void requireAvailable(long amount) {
            if (availableMinor.compareTo(BigInteger.valueOf(amount)) < 0) {
                throw new DomainException("insufficient_available_funds", "Insufficient available funds", 409);
            }
        }
    }

    private final JdbcTemplate sql;

    public OperationalLedger(JdbcTemplate sql) {
        this.sql = sql;
    }

    public static String pending(String merchant) { return "MERCHANT_PAYABLE:" + merchant; }
    public static String available(String merchant) { return "MERCHANT_AVAILABLE:" + merchant; }
    public static String reserved(String merchant) { return "MERCHANT_RESERVED:" + merchant; }
    public static String held(String merchant) { return "MERCHANT_HELD:" + merchant; }
    public static String disputeDebt(String merchant) { return "MERCHANT_DISPUTE_RECEIVABLE:" + merchant; }

    public void lockFunds(String merchant, String currency) {
        sql.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 11))", rs -> {}, merchant + ":" + currency);
    }

    public UUID post(String merchantId, String referenceType, String referenceId, String currency,
                     String description, List<Posting> postings) {
        if (postings == null || postings.size() < 2) {
            throw new DomainException("unbalanced_journal", "Journal entry requires at least two postings", 400);
        }
        BigInteger debits = BigInteger.ZERO;
        BigInteger credits = BigInteger.ZERO;
        for (Posting p : postings) {
            if (p.side() == Side.DEBIT) debits = debits.add(BigInteger.valueOf(p.amountMinor()));
            else credits = credits.add(BigInteger.valueOf(p.amountMinor()));
        }
        if (!debits.equals(credits)) {
            throw new DomainException("unbalanced_journal",
                    "Journal debits (" + debits + ") must equal credits (" + credits + ")", 400);
        }
        UUID id = UUID.randomUUID();
        sql.update("""
                INSERT INTO settlement_journal_entry(id, merchant_id, reference_type, reference_id, currency, description)
                VALUES (?, ?, ?, ?, ?, ?)
                """, id, merchantId, referenceType, referenceId, currency, description);
        int line = 0;
        for (Posting p : postings) {
            sql.update("""
                    INSERT INTO settlement_journal_posting(entry_id, line_number, account, side, amount_minor)
                    VALUES (?, ?, ?, ?, ?)
                    """, id, ++line, p.account(), p.side().name(), p.amountMinor());
        }
        return id;
    }

    public ExtendedBalance balance(String merchant, String currency) {
        return new ExtendedBalance(
                currency,
                creditBalance(merchant, currency, pending(merchant)),
                creditBalance(merchant, currency, available(merchant)),
                creditBalance(merchant, currency, reserved(merchant)),
                creditBalance(merchant, currency, held(merchant)),
                debitBalance(merchant, currency, disputeDebt(merchant)));
    }

    public List<JournalEntry> entries(String merchant, int limit) {
        return sql.query("""
                SELECT id, merchant_id, reference_type, reference_id, currency, description, created_at
                FROM settlement_journal_entry WHERE merchant_id=? ORDER BY created_at DESC, id LIMIT ?
                """, (rs, n) -> {
            UUID id = rs.getObject("id", UUID.class);
            List<Posting> postings = sql.query("""
                    SELECT account, side, amount_minor FROM settlement_journal_posting
                    WHERE entry_id=? ORDER BY line_number
                    """, (p, row) -> new Posting(p.getString("account"),
                    Side.valueOf(p.getString("side")), p.getLong("amount_minor")), id);
            return new JournalEntry(id, rs.getString("merchant_id"), rs.getString("reference_type"),
                    rs.getString("reference_id"), rs.getString("currency").trim(),
                    rs.getString("description"), postings, rs.getTimestamp("created_at").toInstant());
        }, merchant, limit);
    }

    private BigInteger creditBalance(String merchant, String currency, String account) {
        return sum(merchant, currency, account, true);
    }

    private BigInteger debitBalance(String merchant, String currency, String account) {
        return sum(merchant, currency, account, false);
    }

    private BigInteger sum(String merchant, String currency, String account, boolean creditNormal) {
        String expr = creditNormal
                ? "COALESCE(sum(CASE WHEN p.side='CREDIT' THEN p.amount_minor ELSE -p.amount_minor END), 0)"
                : "COALESCE(sum(CASE WHEN p.side='DEBIT' THEN p.amount_minor ELSE -p.amount_minor END), 0)";
        java.math.BigDecimal result = sql.queryForObject("""
                SELECT %s FROM settlement_journal_posting p
                JOIN settlement_journal_entry e ON e.id = p.entry_id
                WHERE e.merchant_id=? AND e.currency=? AND p.account=?
                """.formatted(expr), java.math.BigDecimal.class, merchant, currency, account);
        return result == null ? BigInteger.ZERO : result.toBigIntegerExact();
    }
}
