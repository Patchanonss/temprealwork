package io.meridian.financial.dispute;

import io.meridian.financial.domain.JournalEntry;
import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@DependsOn("schemaMigrator")
public class DisputeStore {
    public record Evidence(UUID id,String reference,String description,Instant createdAt) {}
    public record Event(UUID id,String eventType,String reason,Instant createdAt) {}
    public record Accounting(UUID id,String type,String state,Instant createdAt) {}
    private final JdbcTemplate sql;

    private final RowMapper<Dispute> disputes=(rs,n)->new Dispute(rs.getObject("id",UUID.class),rs.getString("merchant_id"),
            rs.getObject("payment_id",UUID.class),rs.getString("provider_reference"),rs.getString("currency"),
            rs.getLong("amount_minor"),rs.getString("reason"),rs.getTimestamp("deadline").toInstant(),
            Dispute.Status.valueOf(rs.getString("status")),rs.getLong("charged_pending_minor"),rs.getLong("charged_available_minor"),
            rs.getLong("charged_debt_minor"),rs.getString("resolution_reason"),rs.getTimestamp("created_at").toInstant(),
            rs.getTimestamp("updated_at").toInstant());
    private final RowMapper<Evidence> evidence=(rs,n)->new Evidence(rs.getObject("id",UUID.class),rs.getString("reference"),
            rs.getString("description"),rs.getTimestamp("created_at").toInstant());

    public DisputeStore(JdbcTemplate sql) { this.sql=sql; }

    public Optional<Dispute> byReference(String merchant,String reference) {
        return sql.query("SELECT * FROM dispute_case WHERE merchant_id=? AND provider_reference=?",disputes,merchant,reference).stream().findFirst();
    }

    public Optional<Dispute> find(String merchant,UUID id,boolean lock) {
        return sql.query("SELECT * FROM dispute_case WHERE merchant_id=? AND id=?"+(lock?" FOR UPDATE":""),disputes,merchant,id).stream().findFirst();
    }

    public Dispute insert(String merchant,UUID payment,String providerRef,String currency,long amount,String reason,Instant deadline,
                          DisputePostingPolicy.Allocation allocation) {
        return sql.queryForObject("""
                INSERT INTO dispute_case(id,merchant_id,payment_id,provider_reference,currency,amount_minor,reason,deadline,status,
                    charged_pending_minor,charged_available_minor,charged_debt_minor)
                VALUES (?,?,?,?,?,?,?,?,'OPEN',?,?,?) RETURNING *
                """,disputes,UUID.randomUUID(),merchant,payment,providerRef,currency,amount,reason,Timestamp.from(deadline),
                allocation.pending(),allocation.available(),allocation.debt());
    }

    public Dispute transition(UUID id,Dispute.Status status,String reason) {
        return sql.queryForObject("UPDATE dispute_case SET status=?,resolution_reason=?,updated_at=now() WHERE id=? RETURNING *",
                disputes,status.name(),reason,id);
    }

    public List<Dispute> list(String merchant,Dispute.Status status,int limit) {
        if (status==null) return sql.query("SELECT * FROM dispute_case WHERE merchant_id=? ORDER BY deadline,id LIMIT ?",disputes,merchant,limit);
        return sql.query("SELECT * FROM dispute_case WHERE merchant_id=? AND status=? ORDER BY deadline,id LIMIT ?",disputes,merchant,status.name(),limit);
    }

    public Optional<Evidence> evidence(UUID id,String reference) {
        return sql.query("SELECT * FROM dispute_evidence WHERE dispute_id=? AND reference=?",evidence,id,reference).stream().findFirst();
    }

    public Evidence addEvidence(UUID id,String reference,String description) {
        return sql.queryForObject("INSERT INTO dispute_evidence(id,dispute_id,reference,description) VALUES (?,?,?,?) RETURNING *",
                evidence,UUID.randomUUID(),id,reference,description);
    }

    public List<Evidence> evidence(UUID id) {
        return sql.query("SELECT * FROM dispute_evidence WHERE dispute_id=? ORDER BY created_at,id",evidence,id);
    }

    public void event(UUID id,String type,String reason) {
        sql.update("INSERT INTO dispute_event(id,dispute_id,event_type,reason) VALUES (?,?,?,?)",UUID.randomUUID(),id,type,reason);
    }

    public List<Event> events(UUID id) {
        return sql.query("SELECT * FROM dispute_event WHERE dispute_id=? ORDER BY created_at,id",(rs,n)->new Event(
                rs.getObject("id",UUID.class),rs.getString("event_type"),rs.getString("reason"),rs.getTimestamp("created_at").toInstant()),id);
    }

    public List<Accounting> accounting(UUID id) {
        return sql.query("SELECT * FROM dispute_accounting WHERE dispute_id=? ORDER BY created_at,id",(rs,n)->new Accounting(
                rs.getObject("id",UUID.class),rs.getString("type"),rs.getString("state"),rs.getTimestamp("created_at").toInstant()),id);
    }

    public void post(UUID caseId,String type,JournalEntry entry) {
        UUID operation=UUID.randomUUID();
        sql.update("INSERT INTO dispute_accounting(id,dispute_id,type,state) VALUES (?,?,?,'PENDING')",operation,caseId,type);
        sql.update("INSERT INTO journal_entry(id,payment_id,dispute_accounting_id,currency) VALUES (?,?,?,?)",
                entry.id(),entry.paymentId(),operation,entry.currency());
        int line=0;
        for (JournalEntry.Posting posting:entry.postings()) {
            sql.update("INSERT INTO journal_posting(entry_id,line_number,account,side,amount_minor) VALUES (?,?,?,?,?)",
                    entry.id(),++line,posting.account(),posting.side().name(),posting.amountMinor());
        }
        sql.update("UPDATE dispute_accounting SET state='POSTED' WHERE id=?",operation);
    }
}
