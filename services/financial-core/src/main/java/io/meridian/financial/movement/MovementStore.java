package io.meridian.financial.movement;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.meridian.financial.domain.JournalEntry;
import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@DependsOn("schemaMigrator")
public class MovementStore {
    public record Stored(Movement movement, String key, String fingerprint, String liability, Movement initialResponse) {}
    public record Beneficiary(UUID id, String merchantId, String name, String bankReference, String currency, Instant createdAt) {}
    public record SettlementItem(UUID paymentId, long amountMinor) {}

    private final JdbcTemplate sql;
    private final ObjectMapper json;

    public MovementStore(JdbcTemplate sql, ObjectMapper json) {
        this.sql = sql;
        this.json = json;
    }

    private RowMapper<Stored> movementMapper() {
        return (rs, row) -> new Stored(new Movement(rs.getObject("id",UUID.class), rs.getString("merchant_id"),
                Movement.Type.valueOf(rs.getString("type")), Movement.Status.valueOf(rs.getString("status")),
                rs.getObject("payment_id",UUID.class), rs.getObject("beneficiary_id",UUID.class),
                rs.getString("currency"), rs.getLong("amount_minor"), rs.getLong("fee_minor"),
                rs.getString("scenario"), rs.getTimestamp("created_at").toInstant()), rs.getString("idempotency_key"),
                rs.getString("fingerprint"), rs.getString("liability_account"),
                rs.getString("initial_response") == null ? null : decode(rs.getString("initial_response")));
    }
    private final RowMapper<Beneficiary> beneficiaryMapper = (rs, row) -> new Beneficiary(rs.getObject("id",UUID.class),
            rs.getString("merchant_id"),rs.getString("name"),rs.getString("bank_reference"),
            rs.getString("currency"),rs.getTimestamp("created_at").toInstant());

    public void lockFunds(String merchant, String currency) {
        sql.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 1))", rs -> {}, merchant + ":" + currency);
    }

    public Optional<Stored> byKey(String merchant, String key) {
        return sql.query("SELECT * FROM money_movement WHERE merchant_id=? AND idempotency_key=?",
                movementMapper(),merchant,key).stream().findFirst();
    }

    public Optional<Stored> byId(String merchant, UUID id, boolean lock) {
        return sql.query("SELECT * FROM money_movement WHERE merchant_id=? AND id=?" + (lock ? " FOR UPDATE" : ""),
                movementMapper(),merchant,id).stream().findFirst();
    }

    public Stored insert(String merchant, String key, String fingerprint, Movement.Type type, Movement.Status status,
                         UUID paymentId, UUID beneficiaryId, String currency, long amount, long fee, String scenario, String liability) {
        return sql.queryForObject("""
                INSERT INTO money_movement(id,merchant_id,idempotency_key,fingerprint,type,status,payment_id,beneficiary_id,
                    currency,amount_minor,fee_minor,scenario,liability_account)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?) RETURNING *
                """,movementMapper(),UUID.randomUUID(),merchant,key,fingerprint,type.name(),status.name(),paymentId,beneficiaryId,
                currency,amount,fee,scenario,liability);
    }

    public Stored transition(UUID id, Movement.Status status) {
        return sql.queryForObject("UPDATE money_movement SET status=?,updated_at=now(), next_attempt_at=CASE WHEN ?='PENDING' THEN now()+INTERVAL '30 seconds' ELSE next_attempt_at END WHERE id=? RETURNING *",
                movementMapper(),status.name(),status.name(),id);
    }

    public void initial(Movement movement) {
        sql.update("UPDATE money_movement SET initial_response=CAST(? AS jsonb) WHERE id=? AND initial_response IS NULL",
                encode(movement),movement.id());
    }

    public void event(Movement movement, String type) {
        sql.update("INSERT INTO movement_event(id,movement_id,event_type,payload) VALUES (?,?,?,CAST(? AS jsonb)) ON CONFLICT(movement_id,event_type) DO NOTHING",
                UUID.randomUUID(),movement.id(),type,encode(movement));
    }

    public List<Stored> claimDue(int limit) {
        return sql.query("""
                WITH due AS (SELECT id FROM money_movement WHERE status='PENDING' AND next_attempt_at<=now()
                    ORDER BY next_attempt_at,created_at LIMIT ? FOR UPDATE SKIP LOCKED)
                UPDATE money_movement m SET attempt_count=attempt_count+1,
                    next_attempt_at=now()+make_interval(secs=>30*LEAST(16,power(2,LEAST(attempt_count,4))))
                FROM due WHERE m.id=due.id RETURNING m.*
                """,movementMapper(),limit);
    }

    public long allocatedAgainstCapture(UUID paymentId) {
        return amount("SELECT COALESCE(SUM(amount_minor),0)+active_disputed_minor(?) FROM money_movement WHERE payment_id=? AND type='REFUND' AND status IN ('PENDING','COMPLETED')",paymentId,paymentId);
    }

    public boolean pendingRefund(UUID paymentId) {
        return Boolean.TRUE.equals(sql.queryForObject("SELECT EXISTS(SELECT 1 FROM money_movement WHERE payment_id=? AND type='REFUND' AND status='PENDING')",Boolean.class,paymentId));
    }

    public boolean settled(UUID paymentId) {
        return Boolean.TRUE.equals(sql.queryForObject("SELECT EXISTS(SELECT 1 FROM settlement_item WHERE payment_id=?)",Boolean.class,paymentId));
    }

    public boolean captureEligible(UUID paymentId, long delaySeconds) {
        return Boolean.TRUE.equals(sql.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM payment_command WHERE payment_id=? AND operation='CAPTURE'
                    AND state='COMPLETED' AND provider_outcome='APPROVED'
                    AND completed_at<=now()-make_interval(secs=>?))
                """,Boolean.class,paymentId,delaySeconds));
    }

    public void settlementItem(UUID settlement, UUID paymentId, long amount) {
        sql.update("INSERT INTO settlement_item(settlement_id,payment_id,amount_minor) VALUES (?,?,?)",settlement,paymentId,amount);
    }

    public List<SettlementItem> settlementItems(UUID id) {
        return sql.query("SELECT payment_id,amount_minor FROM settlement_item WHERE settlement_id=? ORDER BY payment_id",
                (rs,n)->new SettlementItem(rs.getObject("payment_id",UUID.class),rs.getLong("amount_minor")),id);
    }

    public List<Movement> refunds(String merchant, UUID paymentId) {
        return sql.query("SELECT * FROM money_movement WHERE merchant_id=? AND payment_id=? AND type='REFUND' ORDER BY created_at,id",
                movementMapper(),merchant,paymentId).stream().map(Stored::movement).toList();
    }

    public Optional<Beneficiary> beneficiary(String merchant, UUID id) {
        return sql.query("SELECT * FROM beneficiary WHERE merchant_id=? AND id=?",beneficiaryMapper,merchant,id).stream().findFirst();
    }

    public Optional<Beneficiary> beneficiaryByKey(String merchant, String key) {
        return sql.query("SELECT * FROM beneficiary WHERE merchant_id=? AND idempotency_key=?",beneficiaryMapper,merchant,key).stream().findFirst();
    }

    public Beneficiary insertBeneficiary(String merchant, String key, String name, String reference, String currency) {
        return sql.queryForObject("INSERT INTO beneficiary(id,merchant_id,idempotency_key,name,bank_reference,currency) VALUES (?,?,?,?,?,?) RETURNING *",
                beneficiaryMapper,UUID.randomUUID(),merchant,key,name,reference,currency);
    }

    public List<Beneficiary> beneficiaries(String merchant) {
        return sql.query("SELECT * FROM beneficiary WHERE merchant_id=? ORDER BY created_at,id",beneficiaryMapper,merchant);
    }

    public List<Movement> list(String merchant, Movement.Type type, int limit) {
        return sql.query("SELECT * FROM money_movement WHERE merchant_id=? AND type=? ORDER BY created_at DESC,id LIMIT ?",
                movementMapper(),merchant,type.name(),limit).stream().map(Stored::movement).toList();
    }

    public Balance balance(String merchant,String currency) {
        // A single statement gives a consistent view of journal balances and reservations.
        return sql.queryForObject("""
                WITH totals AS (
                    SELECT COALESCE(SUM(CASE WHEN p.side='CREDIT' THEN p.amount_minor ELSE -p.amount_minor END)
                        FILTER (WHERE p.account=?),0) AS pending,
                        COALESCE(SUM(CASE WHEN p.side='CREDIT' THEN p.amount_minor ELSE -p.amount_minor END)
                        FILTER (WHERE p.account=?),0) AS available
                    FROM journal_posting p JOIN journal_entry e ON e.id=p.entry_id
                    WHERE e.currency=? AND p.account IN (?,?)
                ), holds AS (
                    SELECT COALESCE(SUM(amount_minor),0) AS reserved FROM money_movement
                    WHERE merchant_id=? AND currency=? AND liability_account=?
                        AND status IN ('REQUESTED','APPROVED','PENDING')
                )
                SELECT pending,GREATEST(0,available-reserved-merchant_dispute_debt(?,?)) AS available,
                    reserved,merchant_dispute_debt(?,?) AS debt FROM totals,holds
                """,(rs,n)->new Balance(currency,rs.getBigDecimal("pending").toBigIntegerExact(),
                rs.getBigDecimal("available").toBigIntegerExact(),rs.getBigDecimal("reserved").toBigIntegerExact(),
                rs.getBigDecimal("debt").toBigIntegerExact()),
                PostingPolicy.pending(merchant),PostingPolicy.available(merchant),currency,
                PostingPolicy.pending(merchant),PostingPolicy.available(merchant),merchant,currency,PostingPolicy.available(merchant),merchant,currency,merchant,currency);
    }

    public void journal(JournalEntry entry, UUID movementId) {
        sql.update("INSERT INTO journal_entry(id,payment_id,movement_id,currency) VALUES (?,?,?,?)",
                entry.id(),entry.paymentId(),movementId,entry.currency());
        int line=0;
        for (JournalEntry.Posting posting:entry.postings()) {
            sql.update("INSERT INTO journal_posting(entry_id,line_number,account,side,amount_minor) VALUES (?,?,?,?,?)",
                    entry.id(),++line,posting.account(),posting.side().name(),posting.amountMinor());
        }
    }

    public List<JournalEntry> journal(UUID movementId) {
        return sql.query("SELECT id,payment_id,currency FROM journal_entry WHERE movement_id=?", (rs,n)->{
            UUID id=rs.getObject("id",UUID.class);
            List<JournalEntry.Posting> postings=sql.query("SELECT account,side,amount_minor FROM journal_posting WHERE entry_id=? ORDER BY line_number",
                    (p,line)->new JournalEntry.Posting(p.getString("account"),JournalEntry.Side.valueOf(p.getString("side")),p.getLong("amount_minor")),id);
            return new JournalEntry(id,rs.getObject("payment_id",UUID.class),rs.getString("currency"),postings);
        },movementId);
    }

    private long amount(String query,Object... args) {
        return sql.queryForObject(query,BigDecimal.class,args).longValueExact();
    }

    private String encode(Movement m) {
        try { return json.writeValueAsString(m); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("Cannot encode movement",ex); }
    }
    private Movement decode(String value) {
        try { return json.readValue(value,Movement.class); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("Cannot decode movement",ex); }
    }
}
