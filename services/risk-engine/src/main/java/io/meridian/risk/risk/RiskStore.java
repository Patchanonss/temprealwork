package io.meridian.risk.risk;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.*;

@Repository
@DependsOn("schemaMigrator")
public class RiskStore {
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
    public record Event(UUID id, RiskAssessment.Status status, String action, String actorId, String reason, Instant createdAt) {}

    private final JdbcTemplate sql;
    private final ObjectMapper json;

    private final RowMapper<RiskPolicy> policyMapper = (rs, n) -> new RiskPolicy(
            rs.getString("merchant_id"),
            rs.getString("currency").trim(),
            rs.getLong("max_amount_minor"),
            rs.getLong("review_amount_minor"),
            rs.getInt("velocity_limit"),
            rs.getInt("window_seconds"),
            rs.getObject("max_exposure_minor", Long.class),
            rs.getInt("revision"));

    private final RowMapper<RiskRule> ruleMapper = (rs, n) -> new RiskRule(
            rs.getObject("id", UUID.class),
            rs.getString("merchant_id"),
            rs.getString("name"),
            RiskRule.RuleType.valueOf(rs.getString("rule_type")),
            rs.getString("currency") == null ? null : rs.getString("currency").trim(),
            rs.getObject("threshold_minor", Long.class),
            rs.getObject("velocity_limit", Integer.class),
            rs.getObject("window_seconds", Integer.class),
            List.of((String[]) rs.getArray("list_values").getArray()),
            RiskRule.Action.valueOf(rs.getString("action")),
            rs.getBoolean("shadow"),
            rs.getInt("priority"),
            rs.getBoolean("enabled"),
            rs.getTimestamp("created_at").toInstant(),
            rs.getTimestamp("updated_at").toInstant());

    private final RowMapper<RiskAssessment> assessmentMapper = (rs, n) -> new RiskAssessment(
            rs.getObject("id", UUID.class),
            rs.getObject("payment_id", UUID.class),
            rs.getString("merchant_id"),
            rs.getString("currency").trim(),
            rs.getLong("amount_minor"),
            rs.getString("country") == null ? null : rs.getString("country").trim(),
            rs.getString("merchant_tier"),
            rs.getObject("policy_revision", Integer.class),
            rs.getLong("observed_velocity"),
            rs.getLong("observed_exposure_minor"),
            RiskAssessment.Status.valueOf(rs.getString("status")),
            rs.getString("reason"),
            rs.getString("review_reason"),
            rs.getString("assigned_to"),
            RiskAssessment.EscalationLevel.valueOf(rs.getString("escalation_level")),
            rs.getString("escalation_notes"),
            decodeMap(rs.getString("explanation")),
            rs.getTimestamp("assessed_at").toInstant(),
            rs.getTimestamp("reviewed_at") == null ? null : rs.getTimestamp("reviewed_at").toInstant());

    public RiskStore(JdbcTemplate sql, ObjectMapper json) {
        this.sql = sql;
        this.json = json;
    }

    public void lock(String merchant, String currency) {
        sql.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 3))", rs -> {}, merchant + ":" + currency);
    }

    public Optional<RiskPolicy> policy(String merchant, String currency) {
        return sql.query("SELECT * FROM risk_policy WHERE merchant_id=? AND currency=?", policyMapper, merchant, currency)
                .stream().findFirst();
    }

    public RiskPolicy savePolicy(RiskPolicy p) {
        return sql.queryForObject("""
                INSERT INTO risk_policy(merchant_id,currency,max_amount_minor,review_amount_minor,velocity_limit,window_seconds,max_exposure_minor)
                VALUES (?,?,?,?,?,?,?) ON CONFLICT(merchant_id,currency) DO UPDATE SET
                    max_amount_minor=EXCLUDED.max_amount_minor,
                    review_amount_minor=EXCLUDED.review_amount_minor,
                    velocity_limit=EXCLUDED.velocity_limit,
                    window_seconds=EXCLUDED.window_seconds,
                    max_exposure_minor=EXCLUDED.max_exposure_minor,
                    revision=risk_policy.revision+1,
                    updated_at=now()
                RETURNING *
                """, policyMapper, p.merchantId(), p.currency(), p.maxAmountMinor(),
                p.reviewAmountMinor(), p.velocityLimit(), p.windowSeconds(), p.maxExposureMinor());
    }

    public RiskEvaluator.TierConfig tier(String merchant) {
        return sql.query("SELECT tier, amount_multiplier_bps, velocity_multiplier_bps FROM merchant_risk_tier WHERE merchant_id=?",
                (rs, n) -> new RiskEvaluator.TierConfig(
                        rs.getString("tier"),
                        rs.getInt("amount_multiplier_bps"),
                        rs.getInt("velocity_multiplier_bps")), merchant)
                .stream().findFirst().orElseGet(RiskEvaluator.TierConfig::standard);
    }

    public RiskEvaluator.TierConfig saveTier(String merchant, String tier, int amountBps, int velocityBps, String actorId) {
        return sql.queryForObject("""
                INSERT INTO merchant_risk_tier(merchant_id, tier, amount_multiplier_bps, velocity_multiplier_bps, updated_by, updated_at)
                VALUES (?, ?, ?, ?, ?, now())
                ON CONFLICT(merchant_id) DO UPDATE SET
                    tier=EXCLUDED.tier,
                    amount_multiplier_bps=EXCLUDED.amount_multiplier_bps,
                    velocity_multiplier_bps=EXCLUDED.velocity_multiplier_bps,
                    updated_by=EXCLUDED.updated_by,
                    updated_at=now()
                RETURNING tier, amount_multiplier_bps, velocity_multiplier_bps
                """, (rs, n) -> new RiskEvaluator.TierConfig(
                rs.getString("tier"),
                rs.getInt("amount_multiplier_bps"),
                rs.getInt("velocity_multiplier_bps")), merchant, tier, amountBps, velocityBps, actorId);
    }

    public List<RiskRule> rules(String merchant) {
        return sql.query("SELECT * FROM risk_rule WHERE merchant_id=? ORDER BY priority, name", ruleMapper, merchant);
    }

    public RiskRule saveRule(RiskRule r) {
        String vals = r.values().isEmpty() ? "" : String.join(",", r.values());
        return sql.queryForObject("""
                INSERT INTO risk_rule(id, merchant_id, name, rule_type, currency, threshold_minor,
                    velocity_limit, window_seconds, list_values, action, shadow, priority, enabled, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?,
                    CASE WHEN ? = '' THEN ARRAY[]::TEXT[] ELSE string_to_array(?, ',') END,
                    ?, ?, ?, ?, now())
                ON CONFLICT(merchant_id, name) DO UPDATE SET
                    rule_type=EXCLUDED.rule_type,
                    currency=EXCLUDED.currency,
                    threshold_minor=EXCLUDED.threshold_minor,
                    velocity_limit=EXCLUDED.velocity_limit,
                    window_seconds=EXCLUDED.window_seconds,
                    list_values=EXCLUDED.list_values,
                    action=EXCLUDED.action,
                    shadow=EXCLUDED.shadow,
                    priority=EXCLUDED.priority,
                    enabled=EXCLUDED.enabled,
                    updated_at=now()
                RETURNING *
                """, ruleMapper, r.id() == null ? UUID.randomUUID() : r.id(),
                r.merchantId(), r.name(), r.ruleType().name(), r.currency(),
                r.thresholdMinor(), r.velocityLimit(), r.windowSeconds(),
                vals, vals, r.action().name(), r.shadow(), r.priority(), r.enabled());
    }

    public boolean deleteRule(String merchant, UUID id) {
        return sql.update("DELETE FROM risk_rule WHERE merchant_id=? AND id=?", merchant, id) == 1;
    }

    public long velocity(String merchant, String currency, int windowSeconds) {
        return sql.queryForObject("""
                SELECT count(*) FROM risk_assessment
                WHERE merchant_id=? AND currency=? AND assessed_at >= clock_timestamp() - make_interval(secs => ?)
                """, Long.class, merchant, currency, windowSeconds);
    }

    public long exposure(String merchant, String currency, int windowSeconds) {
        return sql.queryForObject("""
                SELECT COALESCE(sum(amount_minor), 0) FROM risk_assessment
                WHERE merchant_id=? AND currency=?
                  AND status IN ('ALLOW','REVIEW','APPROVED')
                  AND assessed_at >= clock_timestamp() - make_interval(secs => ?)
                """, Long.class, merchant, currency, windowSeconds);
    }

    public Optional<RiskAssessment> payment(UUID paymentId) {
        return sql.query("SELECT * FROM risk_assessment WHERE payment_id=?", assessmentMapper, paymentId).stream().findFirst();
    }

    public RiskAssessment insert(UUID paymentId, String merchantId, String currency, long amountMinor, String country,
                                 String tier, Integer revision, long velocity, long exposure, RiskEvaluator.Result result) {
        return sql.queryForObject("""
                INSERT INTO risk_assessment(id, payment_id, merchant_id, currency, amount_minor, country, merchant_tier,
                    policy_revision, observed_velocity, observed_exposure_minor, status, reason, explanation)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb)) RETURNING *
                """, assessmentMapper, UUID.randomUUID(), paymentId, merchantId, currency, amountMinor, country,
                tier, revision, velocity, exposure, result.status().name(), result.reason(), encodeMap(result.explanation()));
    }

    public Optional<RiskAssessment> assessment(String merchant, UUID id, boolean lock) {
        return sql.query("SELECT * FROM risk_assessment WHERE merchant_id=? AND id=?" + (lock ? " FOR UPDATE" : ""),
                assessmentMapper, merchant, id).stream().findFirst();
    }

    public RiskAssessment review(UUID id, RiskAssessment.Status status, String reason) {
        return sql.queryForObject("""
                UPDATE risk_assessment SET status=?, review_reason=?, reviewed_at=now() WHERE id=? RETURNING *
                """, assessmentMapper, status.name(), reason, id);
    }

    public RiskAssessment assign(UUID id, String assignee) {
        return sql.queryForObject("UPDATE risk_assessment SET assigned_to=? WHERE id=? RETURNING *",
                assessmentMapper, assignee, id);
    }

    public RiskAssessment escalate(UUID id, RiskAssessment.EscalationLevel level, String notes) {
        return sql.queryForObject("UPDATE risk_assessment SET escalation_level=?, escalation_notes=? WHERE id=? RETURNING *",
                assessmentMapper, level.name(), notes, id);
    }

    public void event(UUID assessmentId, RiskAssessment.Status status, String action, String actorId, String reason) {
        sql.update("INSERT INTO risk_review_event(id, assessment_id, status, event_action, actor_id, reason) VALUES (?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), assessmentId, status.name(), action, actorId, reason);
    }

    public List<RiskAssessment> list(String merchant, RiskAssessment.Status status, int limit) {
        if (status == null) {
            return sql.query("SELECT * FROM risk_assessment WHERE merchant_id=? ORDER BY assessed_at DESC, id LIMIT ?",
                    assessmentMapper, merchant, limit);
        }
        return sql.query("SELECT * FROM risk_assessment WHERE merchant_id=? AND status=? ORDER BY assessed_at DESC, id LIMIT ?",
                assessmentMapper, merchant, status.name(), limit);
    }

    public List<Event> events(UUID id) {
        return sql.query("SELECT * FROM risk_review_event WHERE assessment_id=? ORDER BY created_at, id",
                (rs, n) -> new Event(
                        rs.getObject("id", UUID.class),
                        RiskAssessment.Status.valueOf(rs.getString("status")),
                        rs.getString("event_action"),
                        rs.getString("actor_id"),
                        rs.getString("reason"),
                        rs.getTimestamp("created_at").toInstant()), id);
    }

    private String encodeMap(Map<String, Object> map) {
        try {
            return json.writeValueAsString(map == null ? Map.of() : map);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot encode explanation", e);
        }
    }

    private Map<String, Object> decodeMap(String raw) {
        if (raw == null || raw.isBlank()) return Map.of();
        try {
            return json.readValue(raw, MAP_TYPE);
        } catch (JsonProcessingException e) {
            return Map.of();
        }
    }
}
