package io.meridian.financial.reconciliation;

import io.meridian.financial.reporting.FinancialActivity;
import io.meridian.financial.reporting.ReportPeriod;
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
public class ReconciliationStore {
    public record Stored(ReconciliationRun run,String fingerprint) {}
    public record ImportedLine(UUID id,String lineId,FinancialActivity.Type type,UUID reference,long amountMinor,long feeMinor,
                               UUID matchedJournalId,String status) {}
    public record Event(UUID id,ReconciliationException.Status status,String reason,Instant createdAt) {}

    private final JdbcTemplate sql;
    private final String runQuery="""
            SELECT r.*,(SELECT count(*) FROM reconciliation_exception e WHERE e.run_id=r.id AND e.status<>'RESOLVED') AS unresolved
            FROM reconciliation_run r
            """;
    private final RowMapper<Stored> runMapper=(rs,n)->new Stored(new ReconciliationRun(rs.getObject("id",UUID.class),
            rs.getString("merchant_id"),rs.getString("provider_reference"),rs.getString("currency"),
            rs.getTimestamp("period_from").toInstant(),rs.getTimestamp("period_to").toInstant(),
            java.util.Arrays.stream(rs.getString("activity_types").split(",")).map(FinancialActivity.Type::valueOf).toList(),
            ReconciliationRun.Status.valueOf(rs.getString("status")),rs.getInt("expected_count"),rs.getInt("line_count"),
            rs.getInt("exception_count"),rs.getLong("unresolved"),rs.getTimestamp("created_at").toInstant()),rs.getString("fingerprint"));
    private final RowMapper<ReconciliationException> exceptionMapper=(rs,n)->new ReconciliationException(rs.getObject("id",UUID.class),
            rs.getObject("run_id",UUID.class),rs.getObject("line_id",UUID.class),rs.getObject("reference",UUID.class),
            FinancialActivity.Type.valueOf(rs.getString("activity_type")),StatementMatcher.ExceptionType.valueOf(rs.getString("type")),
            ReconciliationException.Status.valueOf(rs.getString("status")),rs.getObject("expected_minor",Long.class),
            rs.getObject("actual_minor",Long.class),rs.getString("reason"),rs.getObject("resolution_journal_id",UUID.class),
            rs.getTimestamp("created_at").toInstant(),rs.getTimestamp("updated_at").toInstant());

    public ReconciliationStore(JdbcTemplate sql) { this.sql=sql; }

    public void lockReference(String merchant,String reference) {
        sql.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 4))",rs->{},merchant.length()+":"+merchant+reference);
    }

    public Optional<Stored> reference(String merchant,String reference) {
        return sql.query(runQuery+" WHERE r.merchant_id=? AND r.provider_reference=?",runMapper,merchant,reference).stream().findFirst();
    }

    public Optional<Stored> run(String merchant,UUID id,boolean lock) {
        return sql.query(runQuery+" WHERE r.merchant_id=? AND r.id=?"+(lock?" FOR UPDATE OF r":""),runMapper,merchant,id).stream().findFirst();
    }

    public UUID insertRun(String merchant,String reference,ReportPeriod period,String fingerprint,String types,int expected,int lines,int exceptions) {
        UUID id=UUID.randomUUID();
        sql.update("""
                INSERT INTO reconciliation_run(id,merchant_id,provider_reference,currency,period_from,period_to,fingerprint,status,activity_types,expected_count,line_count,exception_count)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
                """,id,merchant,reference,period.currency(),Timestamp.from(period.from()),Timestamp.from(period.to()),fingerprint,
                exceptions==0?"MATCHED":"EXCEPTIONS",types,expected,lines,exceptions);
        return id;
    }

    public UUID line(UUID run,StatementMatcher.Match match) {
        UUID id=UUID.randomUUID();
        StatementMatcher.Line line=match.line();
        sql.update("INSERT INTO reconciliation_line(id,run_id,line_id,type,reference,amount_minor,fee_minor,matched_journal_id,status) VALUES (?,?,?,?,?,?,?,?,?)",
                id,run,line.lineId(),line.type().name(),line.reference(),line.amountMinor(),line.feeMinor(),
                match.expected()==null?null:match.expected().journalId(),match.issues().isEmpty()?"MATCHED":"EXCEPTION");
        return id;
    }

    public void issue(UUID run,UUID line,StatementMatcher.Issue issue) {
        UUID id=UUID.randomUUID();
        sql.update("""
                INSERT INTO reconciliation_exception(id,run_id,line_id,reference,activity_type,type,status,expected_minor,actual_minor)
                VALUES (?,?,?,?,?,?,'OPEN',?,?)
                """,id,run,line,issue.reference(),issue.activityType().name(),issue.type().name(),issue.expectedMinor(),issue.actualMinor());
        event(id,ReconciliationException.Status.OPEN,issue.type().name());
    }

    public List<ReconciliationRun> runs(String merchant,int limit) {
        return sql.query(runQuery+" WHERE r.merchant_id=? ORDER BY r.created_at DESC,r.id LIMIT ?",runMapper,merchant,limit)
                .stream().map(Stored::run).toList();
    }

    public List<ImportedLine> lines(UUID run) {
        return sql.query("SELECT * FROM reconciliation_line WHERE run_id=? ORDER BY line_id",(rs,n)->new ImportedLine(
                rs.getObject("id",UUID.class),rs.getString("line_id"),FinancialActivity.Type.valueOf(rs.getString("type")),
                rs.getObject("reference",UUID.class),rs.getLong("amount_minor"),rs.getLong("fee_minor"),
                rs.getObject("matched_journal_id",UUID.class),rs.getString("status")),run);
    }

    public List<ReconciliationException> exceptions(UUID run) {
        return sql.query("SELECT * FROM reconciliation_exception WHERE run_id=? ORDER BY created_at,id",exceptionMapper,run);
    }

    public Optional<ReconciliationException> exception(UUID run,UUID id,boolean lock) {
        return sql.query("SELECT * FROM reconciliation_exception WHERE run_id=? AND id=?"+(lock?" FOR UPDATE":""),exceptionMapper,run,id).stream().findFirst();
    }

    public ReconciliationException transition(UUID id,ReconciliationException.Status status,String reason,UUID journal) {
        return sql.queryForObject("UPDATE reconciliation_exception SET status=?,reason=?,resolution_journal_id=?,updated_at=now() WHERE id=? RETURNING *",
                exceptionMapper,status.name(),reason,journal,id);
    }

    public void event(UUID id,ReconciliationException.Status status,String reason) {
        sql.update("INSERT INTO reconciliation_exception_event(id,exception_id,status,reason) VALUES (?,?,?,?)",
                UUID.randomUUID(),id,status.name(),reason);
    }

    public List<Event> history(UUID id) {
        return sql.query("SELECT * FROM reconciliation_exception_event WHERE exception_id=? ORDER BY created_at,id",
                (rs,n)->new Event(rs.getObject("id",UUID.class),ReconciliationException.Status.valueOf(rs.getString("status")),
                        rs.getString("reason"),rs.getTimestamp("created_at").toInstant()),id);
    }

    public boolean matchingJournal(String merchant,String currency,UUID id) {
        return Boolean.TRUE.equals(sql.queryForObject("SELECT EXISTS(SELECT 1 FROM financial_activity WHERE merchant_id=? AND currency=? AND journal_id=?)",
                Boolean.class,merchant,currency,id));
    }

    public void closeIfResolved(UUID run) {
        sql.update("""
                UPDATE reconciliation_run SET status='RESOLVED' WHERE id=? AND status='EXCEPTIONS'
                AND NOT EXISTS(SELECT 1 FROM reconciliation_exception WHERE run_id=? AND status<>'RESOLVED')
                """,run,run);
    }
}
