package io.meridian.merchant.identity;

import io.meridian.merchant.merchant.Merchant;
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
public class IdentityStore {
    public record Challenge(UUID id, UUID memberId, Member.Purpose purpose, Instant expiresAt) {}
    public record Session(UUID id, UUID memberId, Instant expiresAt) {}
    public record ActiveSessionView(UUID id, UUID memberId, String email, String displayName,
                                    Merchant.Role role, String userAgent, String ipAddress,
                                    Instant lastSeenAt, Instant expiresAt, Instant createdAt) {}
    public record Audit(UUID id, String action, Merchant.Role previousRole, Merchant.Role nextRole,
                        String actorId, Instant createdAt) {}

    private static final String MEMBERS = """
            SELECT m.*, u.email, u.display_name FROM merchant_member m
            JOIN identity_user u ON u.id = m.user_id
            """;
    private final JdbcTemplate sql;

    private final RowMapper<Member> memberMapper = (rs, row) -> new Member(
            rs.getObject("id", UUID.class),
            rs.getString("merchant_id"),
            rs.getObject("user_id", UUID.class),
            rs.getString("email"),
            rs.getString("display_name"),
            Merchant.Role.valueOf(rs.getString("role")),
            Member.Status.valueOf(rs.getString("status")),
            rs.getTimestamp("created_at").toInstant(),
            rs.getTimestamp("updated_at").toInstant());

    public IdentityStore(JdbcTemplate sql) {
        this.sql = sql;
    }

    public UUID user(String email, String displayName) {
        return sql.queryForObject("""
                INSERT INTO identity_user(id,email,display_name) VALUES (?,?,?)
                ON CONFLICT(email) DO UPDATE SET email=EXCLUDED.email RETURNING id
                """, UUID.class, UUID.randomUUID(), email, displayName);
    }

    public Optional<Member> insertMember(String merchant, UUID user, Merchant.Role role) {
        UUID id = UUID.randomUUID();
        int inserted = sql.update(
                "INSERT INTO merchant_member(id,merchant_id,user_id,role,status) VALUES (?,?,?,?,'INVITED') ON CONFLICT DO NOTHING",
                id, merchant, user, role.name());
        return inserted == 1 ? member(id, false) : Optional.empty();
    }

    public Optional<Member> member(UUID id, boolean lock) {
        return sql.query(MEMBERS + " WHERE m.id=?" + (lock ? " FOR UPDATE OF m" : ""), memberMapper, id).stream().findFirst();
    }

    public List<Member> members(String merchant) {
        return sql.query(MEMBERS + " WHERE m.merchant_id=? ORDER BY m.created_at, m.id", memberMapper, merchant);
    }

    public void status(UUID id, Member.Status status) {
        sql.update("UPDATE merchant_member SET status=?, updated_at=now() WHERE id=?", status.name(), id);
    }

    public void role(UUID id, Merchant.Role role) {
        sql.update("UPDATE merchant_member SET role=?, updated_at=now() WHERE id=?", role.name(), id);
    }

    public void audit(UUID member, String action, Merchant.Role before, Merchant.Role after, String actorId) {
        sql.update("INSERT INTO member_audit(id,member_id,action,previous_role,next_role,actor_id) VALUES (?,?,?,?,?,?)",
                UUID.randomUUID(), member, action,
                before == null ? null : before.name(),
                after == null ? null : after.name(),
                actorId);
    }

    public List<Audit> audit(UUID id) {
        return sql.query("SELECT * FROM member_audit WHERE member_id=? ORDER BY created_at, id", (rs, n) -> new Audit(
                rs.getObject("id", UUID.class),
                rs.getString("action"),
                rs.getString("previous_role") == null ? null : Merchant.Role.valueOf(rs.getString("previous_role")),
                rs.getString("next_role") == null ? null : Merchant.Role.valueOf(rs.getString("next_role")),
                rs.getString("actor_id"),
                rs.getTimestamp("created_at").toInstant()), id);
    }

    public Challenge challenge(UUID member, String hash, Member.Purpose purpose, int ttl) {
        sql.update("UPDATE member_challenge SET revoked_at=now() WHERE member_id=? AND purpose=? AND consumed_at IS NULL AND revoked_at IS NULL",
                member, purpose.name());
        return sql.queryForObject("""
                INSERT INTO member_challenge(id,member_id,token_hash,purpose,expires_at)
                VALUES (?,?,?,?,now()+make_interval(secs=>?)) RETURNING id,member_id,purpose,expires_at
                """, (rs, n) -> new Challenge(rs.getObject("id", UUID.class), rs.getObject("member_id", UUID.class),
                Member.Purpose.valueOf(rs.getString("purpose")), rs.getTimestamp("expires_at").toInstant()),
                UUID.randomUUID(), member, hash, purpose.name(), ttl);
    }

    public Optional<Challenge> findChallenge(String hash, boolean lock) {
        return sql.query("""
                SELECT id,member_id,purpose,expires_at FROM member_challenge
                WHERE token_hash=? AND consumed_at IS NULL AND revoked_at IS NULL AND expires_at>clock_timestamp()
                """ + (lock ? " FOR UPDATE" : ""), (rs, n) -> new Challenge(
                rs.getObject("id", UUID.class), rs.getObject("member_id", UUID.class),
                Member.Purpose.valueOf(rs.getString("purpose")), rs.getTimestamp("expires_at").toInstant()),
                hash).stream().findFirst();
    }

    public void consume(UUID id) {
        sql.update("UPDATE member_challenge SET consumed_at=now() WHERE id=?", id);
    }

    public Session session(UUID member, String hash, int ttl, String userAgent, String ipAddress) {
        return sql.queryForObject("""
                INSERT INTO merchant_session(id,member_id,token_hash,user_agent,ip_address,expires_at)
                VALUES (?,?,?,?,?,now()+make_interval(secs=>?)) RETURNING id,member_id,expires_at
                """, (rs, n) -> new Session(rs.getObject("id", UUID.class), rs.getObject("member_id", UUID.class),
                rs.getTimestamp("expires_at").toInstant()), UUID.randomUUID(), member, hash,
                truncate(userAgent, 200), truncate(ipAddress, 80), ttl);
    }

    public Optional<Member> authenticate(String merchant, String hash) {
        return sql.query("""
                WITH hit AS (
                    UPDATE merchant_session SET last_seen_at=clock_timestamp()
                    WHERE token_hash=? AND revoked_at IS NULL AND expires_at>clock_timestamp()
                    RETURNING member_id
                )
                SELECT m.*, u.email, u.display_name FROM hit h
                JOIN merchant_member m ON m.id=h.member_id
                JOIN identity_user u ON u.id=m.user_id
                WHERE m.merchant_id=? AND m.status='ACTIVE'
                """, memberMapper, hash, merchant).stream().findFirst();
    }

    public List<ActiveSessionView> activeSessions(String merchant) {
        return sql.query("""
                SELECT s.id, s.member_id, u.email, u.display_name, m.role, s.user_agent, s.ip_address,
                       s.last_seen_at, s.expires_at, s.created_at
                FROM merchant_session s
                JOIN merchant_member m ON m.id = s.member_id
                JOIN identity_user u ON u.id = m.user_id
                WHERE m.merchant_id=? AND s.revoked_at IS NULL AND s.expires_at > clock_timestamp()
                ORDER BY s.created_at DESC, s.id
                """, (rs, n) -> new ActiveSessionView(
                rs.getObject("id", UUID.class),
                rs.getObject("member_id", UUID.class),
                rs.getString("email"),
                rs.getString("display_name"),
                Merchant.Role.valueOf(rs.getString("role")),
                rs.getString("user_agent"),
                rs.getString("ip_address"),
                rs.getTimestamp("last_seen_at").toInstant(),
                rs.getTimestamp("expires_at").toInstant(),
                rs.getTimestamp("created_at").toInstant()), merchant);
    }

    public boolean revokeSessionById(String merchant, UUID sessionId) {
        return sql.update("""
                UPDATE merchant_session s SET revoked_at=COALESCE(s.revoked_at, now())
                FROM merchant_member m
                WHERE s.member_id = m.id AND m.merchant_id=? AND s.id=?
                """, merchant, sessionId) == 1;
    }

    public Optional<String> revokeSession(String hash) {
        return sql.query("""
                UPDATE merchant_session s SET revoked_at=COALESCE(s.revoked_at, now())
                FROM merchant_member m
                WHERE s.member_id = m.id AND s.token_hash=?
                RETURNING m.merchant_id
                """, (rs, n) -> rs.getString("merchant_id"), hash).stream().findFirst();
    }

    public void revokeCredentials(UUID member) {
        sql.update("UPDATE merchant_session SET revoked_at=now() WHERE member_id=? AND revoked_at IS NULL", member);
        sql.update("UPDATE member_challenge SET revoked_at=now() WHERE member_id=? AND consumed_at IS NULL AND revoked_at IS NULL", member);
    }

    private static String truncate(String value, int max) {
        if (value == null || value.isBlank()) return null;
        return value.length() > max ? value.substring(0, max) : value;
    }
}
