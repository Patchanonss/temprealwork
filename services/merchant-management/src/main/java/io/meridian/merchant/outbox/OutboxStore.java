package io.meridian.merchant.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.meridian.merchant.domain.CorrelationContext;
import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Repository
@DependsOn("schemaMigrator")
public class OutboxStore {
    public record Event(UUID id, String merchantId, String eventType, String aggregateType, String aggregateId,
                        String correlationId, String actorId, String actorRole, String payloadJson,
                        Instant occurredAt, int attemptCount) {}

    private final JdbcTemplate sql;
    private final ObjectMapper json;

    private final RowMapper<Event> mapper = (rs, n) -> new Event(
            rs.getObject("id", UUID.class),
            rs.getString("merchant_id"),
            rs.getString("event_type"),
            rs.getString("aggregate_type"),
            rs.getString("aggregate_id"),
            rs.getString("correlation_id"),
            rs.getString("actor_id"),
            rs.getString("actor_role"),
            rs.getString("payload"),
            rs.getTimestamp("occurred_at").toInstant(),
            rs.getInt("attempt_count"));

    public OutboxStore(JdbcTemplate sql, ObjectMapper json) {
        this.sql = sql;
        this.json = json;
    }

    public UUID append(String merchantId, String eventType, String aggregateType, String aggregateId,
                       String actorId, String actorRole, Map<String, Object> data) {
        UUID id = UUID.randomUUID();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("merchantId", merchantId);
        if (data != null) payload.putAll(data);
        String encoded;
        try {
            encoded = json.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot encode outbox event payload", e);
        }
        sql.update("""
                INSERT INTO merchant_outbox(id,merchant_id,event_type,aggregate_type,aggregate_id,
                    correlation_id,actor_id,actor_role,payload)
                VALUES (?,?,?,?,?,?,?,?,CAST(? AS jsonb))
                """, id, merchantId, eventType, aggregateType, aggregateId,
                CorrelationContext.current(), actorId, actorRole, encoded);
        return id;
    }

    public List<Event> claimDue(int limit, int retrySeconds) {
        return sql.query("""
                WITH due AS (
                    SELECT id FROM merchant_outbox
                    WHERE published_at IS NULL AND dead_at IS NULL AND next_attempt_at <= now()
                    ORDER BY next_attempt_at, occurred_at
                    LIMIT ? FOR UPDATE SKIP LOCKED
                )
                UPDATE merchant_outbox o
                SET attempt_count = o.attempt_count + 1,
                    next_attempt_at = now() + make_interval(secs => ? * LEAST(16, power(2, LEAST(o.attempt_count, 4))))
                FROM due WHERE o.id = due.id
                RETURNING o.*
                """, mapper, limit, retrySeconds);
    }

    public void markPublished(UUID id) {
        sql.update("UPDATE merchant_outbox SET published_at=now(), last_error=NULL WHERE id=?", id);
    }

    public void markRetry(UUID id, String error) {
        sql.update("UPDATE merchant_outbox SET last_error=? WHERE id=?", truncate(error), id);
    }

    public void markDead(UUID id, String error) {
        sql.update("UPDATE merchant_outbox SET dead_at=now(), last_error=? WHERE id=?", truncate(error), id);
    }

    public long pendingCount() {
        return sql.queryForObject("SELECT count(*) FROM merchant_outbox WHERE published_at IS NULL AND dead_at IS NULL", Long.class);
    }

    public long deadCount() {
        return sql.queryForObject("SELECT count(*) FROM merchant_outbox WHERE dead_at IS NOT NULL", Long.class);
    }

    private static String truncate(String value) {
        if (value == null) return "unknown_error";
        return value.length() > 500 ? value.substring(0, 500) : value;
    }
}
