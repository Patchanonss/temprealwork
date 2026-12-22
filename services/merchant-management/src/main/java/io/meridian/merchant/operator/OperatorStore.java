package io.meridian.merchant.operator;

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
public class OperatorStore {
    public record StoredOperator(Operator operator, String passwordHash) {}
    public record Session(UUID id, UUID operatorId, Instant expiresAt) {}
    public record Audit(UUID id, String action, Operator.Role previousRole, Operator.Role nextRole, String actorId, Instant createdAt) {}

    private final JdbcTemplate sql;
    private final RowMapper<Operator> mapper = (rs, n) -> new Operator(
            rs.getObject("id", UUID.class),
            rs.getString("email"),
            rs.getString("display_name"),
            Operator.Role.valueOf(rs.getString("role")),
            rs.getBoolean("active"),
            rs.getTimestamp("created_at").toInstant(),
            rs.getTimestamp("updated_at").toInstant());

    public OperatorStore(JdbcTemplate sql) {
        this.sql = sql;
    }

    public Optional<Operator> create(UUID id, String email, String displayName, Operator.Role role, String passwordHash) {
        return sql.query("""
                INSERT INTO operator_account(id,email,display_name,role,password_hash,active)
                VALUES (?,?,?,?,?,TRUE) ON CONFLICT(email) DO NOTHING RETURNING *
                """, mapper, id, email, displayName, role.name(), passwordHash).stream().findFirst();
    }

    public Optional<StoredOperator> findByEmail(String email) {
        return sql.query("SELECT * FROM operator_account WHERE email=?",
                (rs, n) -> new StoredOperator(mapper.mapRow(rs, n), rs.getString("password_hash")), email).stream().findFirst();
    }

    public Optional<Operator> findById(UUID id, boolean lock) {
        return sql.query("SELECT * FROM operator_account WHERE id=?" + (lock ? " FOR UPDATE" : ""),
                mapper, id).stream().findFirst();
    }

    public List<Operator> list() {
        return sql.query("SELECT * FROM operator_account ORDER BY created_at, id", mapper);
    }

    public void updateRole(UUID id, Operator.Role role) {
        sql.update("UPDATE operator_account SET role=?, updated_at=now() WHERE id=?", role.name(), id);
    }

    public void setActive(UUID id, boolean active) {
        sql.update("UPDATE operator_account SET active=?, updated_at=now() WHERE id=?", active, id);
        if (!active) {
            sql.update("UPDATE operator_session SET revoked_at=now() WHERE operator_id=? AND revoked_at IS NULL", id);
        }
    }

    public Session createSession(UUID operatorId, String tokenHash, int ttlSeconds) {
        return sql.queryForObject("""
                INSERT INTO operator_session(id,operator_id,token_hash,expires_at)
                VALUES (?,?,?,now()+make_interval(secs=>?)) RETURNING id,operator_id,expires_at
                """, (rs, n) -> new Session(rs.getObject("id", UUID.class),
                rs.getObject("operator_id", UUID.class), rs.getTimestamp("expires_at").toInstant()),
                UUID.randomUUID(), operatorId, tokenHash, ttlSeconds);
    }

    public Optional<OperatorPrincipal> authenticateSession(String tokenHash) {
        return sql.query("""
                SELECT o.id, o.email, o.role, s.id AS session_id
                FROM operator_session s
                JOIN operator_account o ON o.id = s.operator_id
                WHERE s.token_hash=? AND s.revoked_at IS NULL AND s.expires_at > clock_timestamp() AND o.active = TRUE
                """, (rs, n) -> new OperatorPrincipal(
                rs.getString("email"),
                rs.getString("email"),
                Operator.Role.valueOf(rs.getString("role")),
                false,
                rs.getObject("session_id", UUID.class)), tokenHash).stream().findFirst();
    }

    public boolean revokeSession(String tokenHash) {
        return sql.update("UPDATE operator_session SET revoked_at=COALESCE(revoked_at,now()) WHERE token_hash=?", tokenHash) == 1;
    }

    public void audit(UUID operatorId, String action, Operator.Role previous, Operator.Role next, String actorId) {
        sql.update("INSERT INTO operator_audit(id,operator_id,action,previous_role,next_role,actor_id) VALUES (?,?,?,?,?,?)",
                UUID.randomUUID(), operatorId, action,
                previous == null ? null : previous.name(),
                next == null ? null : next.name(), actorId);
    }

    public List<Audit> auditHistory(UUID operatorId) {
        return sql.query("SELECT * FROM operator_audit WHERE operator_id=? ORDER BY created_at, id",
                (rs, n) -> new Audit(
                        rs.getObject("id", UUID.class),
                        rs.getString("action"),
                        rs.getString("previous_role") == null ? null : Operator.Role.valueOf(rs.getString("previous_role")),
                        rs.getString("next_role") == null ? null : Operator.Role.valueOf(rs.getString("next_role")),
                        rs.getString("actor_id"),
                        rs.getTimestamp("created_at").toInstant()), operatorId);
    }
}
