package io.meridian.financial.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.meridian.financial.domain.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@DependsOn("schemaMigrator")
public class FinancialStore {
    private final JdbcTemplate sql;
    private final ObjectMapper json;

    public FinancialStore(JdbcTemplate sql, ObjectMapper json) {
        this.sql = sql;
        this.json = json;
    }

    private final RowMapper<Payment> paymentMapper = (rs, row) -> new Payment(
            rs.getObject("id", UUID.class), rs.getString("merchant_id"), rs.getLong("amount_minor"),
            rs.getString("currency"), rs.getString("scenario"), Payment.Status.valueOf(rs.getString("status")),
            rs.getLong("authorized_minor"), rs.getLong("captured_minor"));

    private <T> Optional<T> first(String query, RowMapper<T> mapper, Object... args) {
        return sql.query(query, mapper, args).stream().findFirst();
    }

    public void lockKey(String merchant, String key) {
        // Transaction-scoped advisory locks serialize a merchant's idempotency keys,
        // including first-time commands for which no row exists yet.
        sql.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",
                rs -> {}, merchant.length() + ":" + merchant + key);
    }

    public Optional<Payment> payment(String merchant, UUID id, boolean lock) {
        return first("SELECT * FROM payment WHERE merchant_id = ? AND id = ?" + (lock ? " FOR UPDATE" : ""), paymentMapper, merchant, id);
    }

    public List<Payment> payments(String merchant,Payment.Status status,int limit) {
        if (status==null) return sql.query("SELECT * FROM payment WHERE merchant_id=? ORDER BY created_at DESC,id LIMIT ?",paymentMapper,merchant,limit);
        return sql.query("SELECT * FROM payment WHERE merchant_id=? AND status=? ORDER BY created_at DESC,id LIMIT ?",paymentMapper,merchant,status.name(),limit);
    }

    public void insert(Payment p) {
        sql.update("INSERT INTO payment(id, merchant_id, amount_minor, currency, scenario, status) VALUES (?,?,?,?,?,?)",
                p.id(), p.merchantId(), p.amountMinor(), p.currency(), p.scenario(), p.status().name());
    }

    public void update(Payment p) {
        sql.update("UPDATE payment SET status=?, authorized_minor=?, captured_minor=?, updated_at=now() WHERE id=?",
                p.status().name(), p.authorizedMinor(), p.capturedMinor(), p.id());
    }

    private RowMapper<PaymentCommand> commandMapper() {
        return (rs, row) -> new PaymentCommand(rs.getObject("id", UUID.class), rs.getString("merchant_id"),
                rs.getString("idempotency_key"), rs.getObject("payment_id", UUID.class),
                Payment.Operation.valueOf(rs.getString("operation")), rs.getString("fingerprint"),
                rs.getLong("amount_minor"), rs.getString("state"),
                rs.getString("result") == null ? null : decode(rs.getString("result")),
                rs.getString("provider_outcome") == null ? null : Payment.Outcome.valueOf(rs.getString("provider_outcome")));
    }

    public Optional<PaymentCommand> command(String merchant, String key) {
        return first("SELECT * FROM payment_command WHERE merchant_id=? AND idempotency_key=?", commandMapper(), merchant, key);
    }

    public Optional<PaymentCommand> command(UUID id) {
        return first("SELECT * FROM payment_command WHERE id=?", commandMapper(), id);
    }

    public boolean movementKeyExists(String merchant, String key) {
        return Boolean.TRUE.equals(sql.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM money_movement WHERE merchant_id=? AND idempotency_key=?)
                    OR EXISTS(SELECT 1 FROM beneficiary WHERE merchant_id=? AND idempotency_key=?)
                """, Boolean.class, merchant, key, merchant, key));
    }

    public boolean hasPending(UUID paymentId) {
        return Boolean.TRUE.equals(sql.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM payment_command WHERE payment_id=? AND state='PENDING')", Boolean.class, paymentId));
    }

    public void insert(PaymentCommand c) {
        sql.update("""
                INSERT INTO payment_command(id,merchant_id,idempotency_key,payment_id,operation,fingerprint,amount_minor,state)
                VALUES (?,?,?,?,?,?,?,'PENDING')
                """, c.id(), c.merchantId(), c.key(), c.paymentId(), c.operation().name(), c.fingerprint(), c.amountMinor());
    }

    public List<PaymentCommand> claimDueCommands(int limit, int delaySeconds) {
        return sql.query("""
                WITH due AS (
                    SELECT id FROM payment_command
                    WHERE state='PENDING' AND next_attempt_at <= now()
                    ORDER BY next_attempt_at, created_at
                    LIMIT ? FOR UPDATE SKIP LOCKED
                )
                UPDATE payment_command c
                SET attempt_count = attempt_count + 1,
                    next_attempt_at = now() + make_interval(secs => ? * LEAST(16, power(2, LEAST(attempt_count, 4))))
                FROM due WHERE c.id=due.id
                RETURNING c.*
                """, commandMapper(), limit, delaySeconds);
    }

    public void complete(PaymentCommand c, Payment result, Payment.Outcome outcome) {
        sql.update("UPDATE payment_command SET state='COMPLETED', result=CAST(? AS jsonb), provider_outcome=?, completed_at=now() WHERE id=?",
                encode(result), outcome.name(), c.id());
    }

    public void journal(JournalEntry entry, UUID commandId) {
        sql.update("INSERT INTO journal_entry(id,payment_id,command_id,currency) VALUES (?,?,?,?)",
                entry.id(), entry.paymentId(), commandId, entry.currency());
        int line = 0;
        for (JournalEntry.Posting p : entry.postings()) {
            sql.update("INSERT INTO journal_posting(entry_id,line_number,account,side,amount_minor) VALUES (?,?,?,?,?)",
                    entry.id(), ++line, p.account(), p.side().name(), p.amountMinor());
        }
    }

    public List<JournalEntry> journal(UUID paymentId) {
        return sql.query("SELECT id,currency FROM journal_entry WHERE payment_id=? ORDER BY created_at,id", (rs, row) -> {
            UUID entryId = rs.getObject("id", UUID.class);
            List<JournalEntry.Posting> postings = sql.query(
                    "SELECT account,side,amount_minor FROM journal_posting WHERE entry_id=? ORDER BY line_number",
                    (p, line) -> new JournalEntry.Posting(p.getString("account"),
                            JournalEntry.Side.valueOf(p.getString("side")), p.getLong("amount_minor")), entryId);
            return new JournalEntry(entryId, paymentId, rs.getString("currency"), postings);
        }, paymentId);
    }

    public void event(PaymentCommand command, Payment payment, String type) {
        sql.update("INSERT INTO financial_event(id,payment_id,command_id,event_type,payload) VALUES (?,?,?,?,CAST(? AS jsonb))",
                UUID.randomUUID(), payment.id(), command.id(), type, encode(payment));
    }

    private String encode(Payment payment) {
        try { return json.writeValueAsString(payment); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Cannot encode payment", e); }
    }

    private Payment decode(String value) {
        try { return json.readValue(value, Payment.class); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Cannot decode payment", e); }
    }
}
