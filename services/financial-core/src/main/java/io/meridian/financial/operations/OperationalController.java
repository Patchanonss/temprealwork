package io.meridian.financial.operations;

import io.meridian.financial.merchant.OpsAccess;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
public class OperationalController {
    private final JdbcTemplate jdbc;
    private final PrometheusMetrics metrics;

    public OperationalController(JdbcTemplate jdbc, PrometheusMetrics metrics) {
        this.jdbc = jdbc;
        this.metrics = metrics;
    }

    @GetMapping("/ready")
    public ResponseEntity<Map<String, String>> ready() {
        try {
            jdbc.queryForObject("SELECT 1", Integer.class);
            return ResponseEntity.ok(Map.of("status", "UP"));
        } catch (DataAccessException failure) {
            return ResponseEntity.status(503).body(Map.of("status", "DOWN"));
        }
    }

    @GetMapping(value = "/metrics", produces = PrometheusMetrics.CONTENT_TYPE)
    public ResponseEntity<String> metrics() {
        Map<String, Long> depths = Map.of();
        Map<String, Double> ages = Map.of();
        try {
            depths = queryQueues();
            ages = queryOldestPendingAges();
        } catch (DataAccessException ignored) {
            // Serve process/HTTP metrics even if the database is temporarily unavailable.
        }
        return ResponseEntity.ok()
                .header("Content-Type", PrometheusMetrics.CONTENT_TYPE)
                .body(metrics.render(depths, ages));
    }

    @OpsAccess
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    @GetMapping("/ops/v1/operational-health")
    public Snapshot snapshot() {
        var migrations = jdbc.query("SELECT version, checksum FROM schema_migration ORDER BY version",
                (row, index) -> new Migration(row.getString("version"), row.getString("checksum")));
        return new Snapshot("UP", migrations, queryQueues(), queryOldestPendingAges());
    }

    private Map<String, Long> queryQueues() {
        var queues = new LinkedHashMap<String, Long>();
        queues.put("paymentCommands", count("SELECT count(*) FROM payment_command WHERE state='PENDING'"));
        queues.put("movements", count("SELECT count(*) FROM money_movement WHERE status='PENDING'"));
        queues.put("webhookDeliveries", count("SELECT count(*) FROM webhook_delivery WHERE status IN ('QUEUED','RETRYING','IN_FLIGHT')"));
        queues.put("deadWebhooks", count("SELECT count(*) FROM webhook_delivery WHERE status='DEAD'"));
        queues.put("expiredWebhookLeases", count("SELECT count(*) FROM webhook_delivery WHERE status='IN_FLIGHT' AND lease_expires_at <= now()"));
        queues.put("duePaymentCommands", count("SELECT count(*) FROM payment_command WHERE state='PENDING' AND next_attempt_at <= now()"));
        queues.put("dueMovements", count("SELECT count(*) FROM money_movement WHERE status='PENDING' AND next_attempt_at <= now()"));
        queues.put("paymentOutboxPending", count("SELECT count(*) FROM financial_event WHERE kafka_published_at IS NULL AND kafka_dead_at IS NULL"));
        queues.put("paymentOutboxDead", count("SELECT count(*) FROM financial_event WHERE kafka_dead_at IS NOT NULL"));
        queues.put("settlementOutboxPending", count("SELECT count(*) FROM movement_event WHERE kafka_published_at IS NULL AND kafka_dead_at IS NULL"));
        queues.put("settlementOutboxDead", count("SELECT count(*) FROM movement_event WHERE kafka_dead_at IS NOT NULL"));
        return queues;
    }

    private Map<String, Double> queryOldestPendingAges() {
        var ages = new LinkedHashMap<String, Double>();
        ages.put("paymentCommands", oldestAgeSeconds("SELECT GREATEST(0, EXTRACT(EPOCH FROM (now() - min(created_at))))::double precision FROM payment_command WHERE state='PENDING'"));
        ages.put("movements", oldestAgeSeconds("SELECT GREATEST(0, EXTRACT(EPOCH FROM (now() - min(created_at))))::double precision FROM money_movement WHERE status='PENDING'"));
        ages.put("webhookDeliveries", oldestAgeSeconds("SELECT GREATEST(0, EXTRACT(EPOCH FROM (now() - min(created_at))))::double precision FROM webhook_delivery WHERE status IN ('QUEUED','RETRYING','IN_FLIGHT')"));
        ages.put("paymentOutboxPending", oldestAgeSeconds("SELECT GREATEST(0, EXTRACT(EPOCH FROM (now() - min(created_at))))::double precision FROM financial_event WHERE kafka_published_at IS NULL AND kafka_dead_at IS NULL"));
        ages.put("settlementOutboxPending", oldestAgeSeconds("SELECT GREATEST(0, EXTRACT(EPOCH FROM (now() - min(created_at))))::double precision FROM movement_event WHERE kafka_published_at IS NULL AND kafka_dead_at IS NULL"));
        return ages;
    }

    private long count(String sql) {
        Long value = jdbc.queryForObject(sql, Long.class);
        return value == null ? 0L : value;
    }

    private Double oldestAgeSeconds(String sql) {
        Double value = jdbc.queryForObject(sql, Double.class);
        if (value == null) return null;
        return Math.round(Math.max(0.0, value) * 1000.0) / 1000.0;
    }

    public record Migration(String version, String checksum) {}
    public record Snapshot(String status, List<Migration> migrations, Map<String, Long> queues,
                           Map<String, Double> oldestPendingAgeSeconds) {}
}
