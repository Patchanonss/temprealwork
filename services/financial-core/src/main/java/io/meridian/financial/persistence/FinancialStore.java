package io.meridian.financial.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.meridian.financial.domain.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@DependsOn("schemaMigrator")
public class FinancialStore {
    public record PaymentRow(Payment payment, Instant createdAt) {}
    public record PaymentCursor(Instant createdAt, UUID id) {}
    public record CaptureRecord(UUID id, UUID paymentId, UUID commandId, long amountMinor, String currency,
                                boolean finalCapture, Instant createdAt) {}
    public record ScaChallenge(UUID id, UUID paymentId, String merchantId, String method, String status,
                               Instant createdAt, Instant completedAt) {}

    private final JdbcTemplate sql;
    private final ObjectMapper json;

    public FinancialStore(JdbcTemplate sql, ObjectMapper json) {
        this.sql = sql;
        this.json = json;
    }

    private static Instant instant(java.sql.ResultSet rs, String col) throws java.sql.SQLException {
        Timestamp ts = rs.getTimestamp(col);
        return ts == null ? null : ts.toInstant();
    }

    private final RowMapper<Payment> paymentMapper = (rs, row) -> new Payment(
            rs.getObject("id", UUID.class), rs.getString("merchant_id"), rs.getLong("amount_minor"),
            rs.getString("currency"), rs.getString("scenario"), Payment.Status.valueOf(rs.getString("status")),
            rs.getLong("authorized_minor"), rs.getLong("captured_minor"),
            rs.getLong("reversed_minor"), instant(rs, "auth_expires_at"),
            Payment.CaptureMode.valueOf(rs.getString("capture_mode")), rs.getBoolean("sca_required"));

    private final RowMapper<PaymentRow> paymentRowMapper = (rs, row) ->
            new PaymentRow(paymentMapper.mapRow(rs, row), instant(rs, "created_at"));

    private final RowMapper<CaptureRecord> captureMapper = (rs, row) -> new CaptureRecord(
            rs.getObject("id", UUID.class), rs.getObject("payment_id", UUID.class),
            rs.getObject("command_id", UUID.class), rs.getLong("amount_minor"),
            rs.getString("currency"), rs.getBoolean("final_capture"), instant(rs, "created_at"));

    private final RowMapper<ScaChallenge> scaMapper = (rs, row) -> new ScaChallenge(
            rs.getObject("id", UUID.class), rs.getObject("payment_id", UUID.class),
            rs.getString("merchant_id"), rs.getString("method"), rs.getString("status"),
            instant(rs, "created_at"), instant(rs, "completed_at"));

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

    public List<Payment> payments(String merchant, Payment.Status status, int limit) {
        return paymentsPage(merchant, status, null, null, null, limit).stream().map(PaymentRow::payment).toList();
    }

    public List<PaymentRow> paymentsPage(String merchant, Payment.Status status, Instant from, Instant to,
                                         PaymentCursor cursor, int limit) {
        StringBuilder query = new StringBuilder("SELECT * FROM payment WHERE merchant_id=?");
        List<Object> params = new ArrayList<>();
        params.add(merchant);
        if (status != null) {
            query.append(" AND status=?");
            params.add(status.name());
        }
        if (from != null) {
            query.append(" AND created_at>=?");
            params.add(Timestamp.from(from));
        }
        if (to != null) {
            query.append(" AND created_at<?");
            params.add(Timestamp.from(to));
        }
        if (cursor != null) {
            query.append(" AND (created_at, id) < (?, ?)");
            params.add(Timestamp.from(cursor.createdAt()));
            params.add(cursor.id());
        }
        query.append(" ORDER BY created_at DESC, id DESC LIMIT ?");
        params.add(limit);
        return sql.query(query.toString(), paymentRowMapper, params.toArray());
    }

    public List<Payment> findExpiredAuthorized(int limit) {
        return sql.query("""
                SELECT * FROM payment
                WHERE status='AUTHORIZED' AND auth_expires_at IS NOT NULL AND auth_expires_at <= now()
                ORDER BY auth_expires_at ASC, id ASC
                LIMIT ?
                """, paymentMapper, limit);
    }

    public void insert(Payment p) {
        sql.update("""
                INSERT INTO payment(id, merchant_id, amount_minor, currency, scenario, status,
                                    reversed_minor, auth_expires_at, capture_mode, sca_required)
                VALUES (?,?,?,?,?,?,?,?,?,?)
                """,
                p.id(), p.merchantId(), p.amountMinor(), p.currency(), p.scenario(), p.status().name(),
                p.reversedMinor(), p.authExpiresAt() == null ? null : Timestamp.from(p.authExpiresAt()),
                p.captureMode().name(), p.scaRequired());
    }

    public void update(Payment p) {
        sql.update("""
                UPDATE payment
                SET status=?, authorized_minor=?, captured_minor=?, reversed_minor=?, auth_expires_at=?, updated_at=now()
                WHERE id=?
                """,
                p.status().name(), p.authorizedMinor(), p.capturedMinor(), p.reversedMinor(),
                p.authExpiresAt() == null ? null : Timestamp.from(p.authExpiresAt()), p.id());
    }

    public void insertCapture(UUID paymentId, UUID commandId, String merchantId, long amountMinor,
                              String currency, boolean finalCapture) {
        sql.update("""
                INSERT INTO payment_capture(id, payment_id, command_id, merchant_id, amount_minor, currency, final_capture)
                VALUES (?,?,?,?,?,?,?) ON CONFLICT (command_id) DO NOTHING
                """, UUID.randomUUID(), paymentId, commandId, merchantId, amountMinor, currency, finalCapture);
    }

    public List<CaptureRecord> captures(UUID paymentId) {
        return sql.query("SELECT * FROM payment_capture WHERE payment_id=? ORDER BY created_at, id",
                captureMapper, paymentId);
    }

    public ScaChallenge createScaChallenge(UUID paymentId, String merchantId, String method) {
        UUID id = UUID.randomUUID();
        return sql.queryForObject("""
                INSERT INTO payment_sca_challenge(id, payment_id, merchant_id, method, status)
                VALUES (?,?,?,?,'PENDING') RETURNING *
                """, scaMapper, id, paymentId, merchantId, method == null ? "3DS_CHALLENGE" : method);
    }

    public Optional<ScaChallenge> latestScaChallenge(UUID paymentId) {
        return first("SELECT * FROM payment_sca_challenge WHERE payment_id=? ORDER BY created_at DESC LIMIT 1",
                scaMapper, paymentId);
    }

    public Optional<ScaChallenge> completeScaChallenge(UUID paymentId, String status) {
        return sql.query("""
                UPDATE payment_sca_challenge
                SET status=?, completed_at=now()
                WHERE id = (SELECT id FROM payment_sca_challenge WHERE payment_id=? AND status='PENDING' ORDER BY created_at DESC LIMIT 1)
                RETURNING *
                """, scaMapper, status, paymentId).stream().findFirst();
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
