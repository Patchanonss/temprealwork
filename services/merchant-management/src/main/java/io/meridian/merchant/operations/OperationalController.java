package io.meridian.merchant.operations;

import io.meridian.merchant.outbox.OutboxStore;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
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
        return Map.of("status", "UP", "service", "merchant-management");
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
                "merchantOutboxPending", outbox.pendingCount(),
                "merchantOutboxDead", outbox.deadCount(),
                "pendingApprovals", jdbc.queryForObject("SELECT count(*) FROM approval_request WHERE status='PENDING'", Long.class),
                "pendingKycDocuments", jdbc.queryForObject("SELECT count(*) FROM kyc_document WHERE status='SUBMITTED'", Long.class)));
    }
}
