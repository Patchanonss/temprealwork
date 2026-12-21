package io.meridian.financial.operations;

import io.meridian.financial.merchant.OpsAccess;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
public class OperationalController {
    private final JdbcTemplate jdbc;

    public OperationalController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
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

    @OpsAccess
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    @GetMapping("/ops/v1/operational-health")
    public Snapshot snapshot() {
        var migrations = jdbc.query("SELECT version, checksum FROM schema_migration ORDER BY version",
                (row, index) -> new Migration(row.getString("version"), row.getString("checksum")));
        var queues = Map.of(
                "paymentCommands", count("SELECT count(*) FROM payment_command WHERE state='PENDING'"),
                "movements", count("SELECT count(*) FROM money_movement WHERE status='PENDING'"),
                "webhookDeliveries", count("SELECT count(*) FROM webhook_delivery WHERE status IN ('QUEUED','RETRYING','IN_FLIGHT')"),
                "deadWebhooks", count("SELECT count(*) FROM webhook_delivery WHERE status='DEAD'"),
                "expiredWebhookLeases", count("SELECT count(*) FROM webhook_delivery WHERE status='IN_FLIGHT' AND lease_expires_at <= now()"),
                "duePaymentCommands", count("SELECT count(*) FROM payment_command WHERE state='PENDING' AND next_attempt_at <= now()"),
                "dueMovements", count("SELECT count(*) FROM money_movement WHERE status='PENDING' AND next_attempt_at <= now()"));
        return new Snapshot("UP", migrations, queues);
    }

    private long count(String sql) {
        return jdbc.queryForObject(sql, Long.class);
    }

    public record Migration(String version, String checksum) {}
    public record Snapshot(String status, List<Migration> migrations, Map<String, Long> queues) {}
}
