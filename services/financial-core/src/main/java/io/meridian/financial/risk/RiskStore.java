package io.meridian.financial.risk;

import io.meridian.financial.domain.Payment;
import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@DependsOn("schemaMigrator")
public class RiskStore {
    public record Event(UUID id, RiskAssessment.Status status, String reason, Instant createdAt) {}
    private final JdbcTemplate sql;
    private final RowMapper<RiskPolicy> policy = (rs,n) -> new RiskPolicy(rs.getString("merchant_id"),rs.getString("currency"),
            rs.getLong("max_amount_minor"),rs.getLong("review_amount_minor"),rs.getInt("velocity_limit"),
            rs.getInt("window_seconds"),rs.getInt("revision"));
    private final RowMapper<RiskAssessment> assessment = (rs,n) -> new RiskAssessment(rs.getObject("id",UUID.class),
            rs.getObject("payment_id",UUID.class),rs.getString("merchant_id"),rs.getString("currency"),
            rs.getLong("amount_minor"), rs.getObject("policy_revision",Integer.class),rs.getLong("observed_velocity"),
            RiskAssessment.Status.valueOf(rs.getString("status")),rs.getString("reason"),rs.getString("review_reason"),
            rs.getTimestamp("assessed_at").toInstant(),
            rs.getTimestamp("reviewed_at")==null?null:rs.getTimestamp("reviewed_at").toInstant());

    public RiskStore(JdbcTemplate sql) { this.sql = sql; }

    public void lock(String merchant,String currency) {
        sql.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 3))",rs->{},merchant+":"+currency);
    }

    public Optional<RiskPolicy> policy(String merchant,String currency) {
        return sql.query("SELECT * FROM risk_policy WHERE merchant_id=? AND currency=?",policy,merchant,currency).stream().findFirst();
    }

    public RiskPolicy save(RiskPolicy p) {
        return sql.queryForObject("""
                INSERT INTO risk_policy(merchant_id,currency,max_amount_minor,review_amount_minor,velocity_limit,window_seconds)
                VALUES (?,?,?,?,?,?) ON CONFLICT(merchant_id,currency) DO UPDATE SET
                    max_amount_minor=EXCLUDED.max_amount_minor,review_amount_minor=EXCLUDED.review_amount_minor,
                    velocity_limit=EXCLUDED.velocity_limit,window_seconds=EXCLUDED.window_seconds,
                    revision=risk_policy.revision+1,updated_at=now()
                RETURNING *
                """,policy,p.merchantId(),p.currency(),p.maxAmountMinor(),p.reviewAmountMinor(),p.velocityLimit(),p.windowSeconds());
    }

    public long velocity(String merchant,String currency,int windowSeconds) {
        return sql.queryForObject("""
                SELECT count(*) FROM risk_assessment WHERE merchant_id=? AND currency=?
                AND assessed_at>=clock_timestamp()-make_interval(secs=>?)
                """,Long.class,merchant,currency,windowSeconds);
    }

    public Optional<RiskAssessment> payment(UUID id) {
        return sql.query("SELECT * FROM risk_assessment WHERE payment_id=?",assessment,id).stream().findFirst();
    }

    public RiskAssessment insert(Payment p,Integer revision,long velocity,RiskPolicy.Decision result) {
        return sql.queryForObject("""
                INSERT INTO risk_assessment(id,payment_id,merchant_id,currency,amount_minor,policy_revision,observed_velocity,status,reason)
                VALUES (?,?,?,?,?,?,?,?,?) RETURNING *
                """,assessment,UUID.randomUUID(),p.id(),p.merchantId(),p.currency(),p.amountMinor(),revision,velocity,
                result.status().name(),result.reason());
    }

    public Optional<RiskAssessment> assessment(String merchant,UUID id,boolean lock) {
        return sql.query("SELECT * FROM risk_assessment WHERE merchant_id=? AND id=?"+(lock?" FOR UPDATE":""),
                assessment,merchant,id).stream().findFirst();
    }

    public RiskAssessment review(UUID id,RiskAssessment.Status status,String reason) {
        return sql.queryForObject("UPDATE risk_assessment SET status=?,review_reason=?,reviewed_at=now() WHERE id=? RETURNING *",
                assessment,status.name(),reason,id);
    }

    public void event(RiskAssessment a,String reason) {
        sql.update("INSERT INTO risk_review_event(id,assessment_id,status,reason) VALUES (?,?,?,?)",
                UUID.randomUUID(),a.id(),a.status().name(),reason);
    }

    public List<RiskAssessment> list(String merchant,RiskAssessment.Status status,int limit) {
        if (status==null) return sql.query("SELECT * FROM risk_assessment WHERE merchant_id=? ORDER BY assessed_at DESC,id LIMIT ?",
                assessment,merchant,limit);
        return sql.query("SELECT * FROM risk_assessment WHERE merchant_id=? AND status=? ORDER BY assessed_at DESC,id LIMIT ?",
                assessment,merchant,status.name(),limit);
    }

    public List<Event> events(UUID id) {
        return sql.query("SELECT * FROM risk_review_event WHERE assessment_id=? ORDER BY created_at,id",
                (rs,n)->new Event(rs.getObject("id",UUID.class),RiskAssessment.Status.valueOf(rs.getString("status")),
                        rs.getString("reason"),rs.getTimestamp("created_at").toInstant()),id);
    }
}
