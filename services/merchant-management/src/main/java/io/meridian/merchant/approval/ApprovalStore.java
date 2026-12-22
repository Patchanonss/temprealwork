package io.meridian.merchant.approval;

import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@DependsOn("schemaMigrator")
public class ApprovalStore {
    private final JdbcTemplate sql;
    private final RowMapper<ApprovalRequest> mapper = (rs, n) -> new ApprovalRequest(
            rs.getObject("id", UUID.class),
            rs.getString("merchant_id"),
            ApprovalRequest.ActionType.valueOf(rs.getString("action_type")),
            rs.getString("resource_type"),
            rs.getString("resource_id"),
            rs.getString("payload"),
            ApprovalRequest.Status.valueOf(rs.getString("status")),
            rs.getString("requested_by"),
            rs.getString("requested_role"),
            rs.getString("reason"),
            rs.getString("decided_by"),
            rs.getString("decided_role"),
            rs.getString("decision_reason"),
            rs.getTimestamp("created_at").toInstant(),
            rs.getTimestamp("decided_at") == null ? null : rs.getTimestamp("decided_at").toInstant());

    public ApprovalStore(JdbcTemplate sql) {
        this.sql = sql;
    }

    public ApprovalRequest insert(UUID id, String merchantId, ApprovalRequest.ActionType actionType,
                                  String resourceType, String resourceId, String payloadJson,
                                  String requestedBy, String requestedRole, String reason) {
        return sql.queryForObject("""
                INSERT INTO approval_request(id,merchant_id,action_type,resource_type,resource_id,
                    payload,status,requested_by,requested_role,reason)
                VALUES (?,?,?,?,?,CAST(? AS jsonb),'PENDING',?,?,?) RETURNING *
                """, mapper, id, merchantId, actionType.name(), resourceType, resourceId,
                payloadJson, requestedBy, requestedRole, reason);
    }

    public Optional<ApprovalRequest> find(UUID id, boolean lock) {
        return sql.query("SELECT * FROM approval_request WHERE id=?" + (lock ? " FOR UPDATE" : ""),
                mapper, id).stream().findFirst();
    }

    public List<ApprovalRequest> list(ApprovalRequest.Status status, String merchantId, int limit) {
        if (status != null && merchantId != null) {
            return sql.query("SELECT * FROM approval_request WHERE status=? AND merchant_id=? ORDER BY created_at DESC LIMIT ?",
                    mapper, status.name(), merchantId, limit);
        }
        if (status != null) {
            return sql.query("SELECT * FROM approval_request WHERE status=? ORDER BY created_at DESC LIMIT ?",
                    mapper, status.name(), limit);
        }
        if (merchantId != null) {
            return sql.query("SELECT * FROM approval_request WHERE merchant_id=? ORDER BY created_at DESC LIMIT ?",
                    mapper, merchantId, limit);
        }
        return sql.query("SELECT * FROM approval_request ORDER BY created_at DESC LIMIT ?", mapper, limit);
    }

    public ApprovalRequest decide(UUID id, ApprovalRequest.Status status, String decidedBy,
                                  String decidedRole, String decisionReason) {
        return sql.queryForObject("""
                UPDATE approval_request
                SET status=?, decided_by=?, decided_role=?, decision_reason=?, decided_at=now()
                WHERE id=? RETURNING *
                """, mapper, status.name(), decidedBy, decidedRole, decisionReason, id);
    }
}
