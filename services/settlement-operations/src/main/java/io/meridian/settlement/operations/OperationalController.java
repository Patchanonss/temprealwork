package io.meridian.settlement.operations;

import io.meridian.settlement.outbox.OutboxStore;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
public class OperationalController {
    private final JdbcTemplate jdbc;
    private final OutboxStore outbox;

    public OperationalController(JdbcTemplate jdbc, OutboxStore outbox) {
        this.jdbc = jdbc;
        this.outbox = outbox;
    }

    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of("status", "UP", "service", "settlement-operations");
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

    @GetMapping("/internal/v1/health/queues")
    public Map<String, Object> queues() {
        var migrations = jdbc.query("SELECT version, checksum FROM schema_migration ORDER BY version",
                (row, index) -> Map.of("version", row.getString("version"), "checksum", row.getString("checksum")));
        return Map.of("status", "UP", "migrations", migrations, "queues", Map.of(
                "settlementOutboxPending", outbox.pendingCount(),
                "settlementOutboxDead", outbox.deadCount(),
                "heldReserves", jdbc.queryForObject("SELECT count(*) FROM rolling_reserve WHERE status='HELD'", Long.class),
                "activeManualHolds", jdbc.queryForObject("SELECT count(*) FROM manual_hold WHERE status='ACTIVE'", Long.class),
                "pendingAdjustments", jdbc.queryForObject("SELECT count(*) FROM adjustment_journal WHERE status='PENDING'", Long.class),
                "openDisputes", jdbc.queryForObject("SELECT count(*) FROM dispute_case WHERE status IN ('OPEN','EVIDENCE_SUBMITTED','REPRESENTED')", Long.class)));
    }
}
