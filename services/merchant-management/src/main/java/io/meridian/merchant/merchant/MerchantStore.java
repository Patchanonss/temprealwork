package io.meridian.merchant.merchant;

import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@DependsOn("schemaMigrator")
public class MerchantStore {
    public record ApiKey(UUID id, String merchantId, String name, Merchant.Role role, List<String> scopes,
                         Instant graceExpiresAt, UUID replacedById, Instant createdAt, Instant revokedAt) {}
    public record Review(UUID id, String action, Merchant.Status previousStatus, Merchant.Status nextStatus,
                         String reason, String actorId, String actorRole, Instant createdAt) {}

    private final JdbcTemplate sql;
    private final RowMapper<Merchant> merchantMapper = (rs, row) -> new Merchant(
            rs.getString("merchant_id"),
            rs.getString("legal_name"),
            rs.getString("country").trim(),
            Merchant.Status.valueOf(rs.getString("status")),
            Merchant.RiskTier.valueOf(rs.getString("risk_tier")),
            rs.getString("tax_id"),
            (Boolean) rs.getObject("kyc_enforcement_override"),
            rs.getTimestamp("created_at").toInstant(),
            rs.getTimestamp("updated_at").toInstant());

    private final RowMapper<ApiKey> keyMapper = (rs, row) -> new ApiKey(
            rs.getObject("id", UUID.class),
            rs.getString("merchant_id"),
            rs.getString("name"),
            Merchant.Role.valueOf(rs.getString("role")),
            List.copyOf(Arrays.asList((String[]) rs.getArray("scopes").getArray())),
            rs.getTimestamp("grace_expires_at") == null ? null : rs.getTimestamp("grace_expires_at").toInstant(),
            rs.getObject("replaced_by_id", UUID.class),
            rs.getTimestamp("created_at").toInstant(),
            rs.getTimestamp("revoked_at") == null ? null : rs.getTimestamp("revoked_at").toInstant());

    public MerchantStore(JdbcTemplate sql) {
        this.sql = sql;
    }

    public Optional<Merchant> find(String id, boolean lock) {
        return sql.query("SELECT * FROM merchant_profile WHERE merchant_id=?" + (lock ? " FOR UPDATE" : ""),
                merchantMapper, id).stream().findFirst();
    }

    public List<Merchant> merchants(Merchant.Status status, int limit) {
        if (status == null) {
            return sql.query("SELECT * FROM merchant_profile ORDER BY created_at DESC, merchant_id LIMIT ?", merchantMapper, limit);
        }
        return sql.query("SELECT * FROM merchant_profile WHERE status=? ORDER BY created_at DESC, merchant_id LIMIT ?",
                merchantMapper, status.name(), limit);
    }

    public boolean insert(String id, String legalName, String country, Merchant.RiskTier riskTier,
                          String taxId, Boolean kycEnforcementOverride) {
        return sql.update("""
                INSERT INTO merchant_profile(merchant_id,legal_name,country,status,risk_tier,tax_id,kyc_enforcement_override)
                VALUES (?,?,?,'DRAFT',?,?,?) ON CONFLICT DO NOTHING
                """, id, legalName, country, riskTier.name(), taxId, kycEnforcementOverride) == 1;
    }

    public void status(String id, Merchant.Status status) {
        sql.update("UPDATE merchant_profile SET status=?, updated_at=now() WHERE merchant_id=?", status.name(), id);
    }

    public void updateRiskTier(String id, Merchant.RiskTier tier) {
        sql.update("UPDATE merchant_profile SET risk_tier=?, updated_at=now() WHERE merchant_id=?", tier.name(), id);
    }

    public void updateTaxId(String id, String taxId) {
        sql.update("UPDATE merchant_profile SET tax_id=?, updated_at=now() WHERE merchant_id=?", taxId, id);
    }

    public void updateKycOverride(String id, Boolean override) {
        sql.update("UPDATE merchant_profile SET kyc_enforcement_override=?, updated_at=now() WHERE merchant_id=?", override, id);
    }

    public void audit(String id, String action, Merchant.Status before, Merchant.Status after,
                      String reason, String actorId, String actorRole) {
        sql.update("""
                INSERT INTO merchant_review(id,merchant_id,action,previous_status,next_status,reason,actor_id,actor_role)
                VALUES (?,?,?,?,?,?,?,?)
                """, UUID.randomUUID(), id, action, before == null ? null : before.name(), after.name(),
                reason, actorId, actorRole);
    }

    public List<Review> reviews(String id) {
        return sql.query("SELECT * FROM merchant_review WHERE merchant_id=? ORDER BY created_at, id", (rs, n) ->
                new Review(rs.getObject("id", UUID.class), rs.getString("action"),
                        rs.getString("previous_status") == null ? null : Merchant.Status.valueOf(rs.getString("previous_status")),
                        Merchant.Status.valueOf(rs.getString("next_status")),
                        rs.getString("reason"), rs.getString("actor_id"), rs.getString("actor_role"),
                        rs.getTimestamp("created_at").toInstant()), id);
    }

    public ApiKey insertKey(UUID id, String merchant, String name, String hash, Merchant.Role role, List<String> scopes) {
        return sql.queryForObject("""
                INSERT INTO merchant_api_key(id,merchant_id,name,token_hash,role,scopes)
                VALUES (?,?,?,?,?,string_to_array(?,',')) RETURNING *
                """, keyMapper, id, merchant, name, hash, role.name(), String.join(",", scopes));
    }

    public Optional<ApiKey> findKey(String merchant, UUID id, boolean lock) {
        return sql.query("SELECT * FROM merchant_api_key WHERE merchant_id=? AND id=?" + (lock ? " FOR UPDATE" : ""),
                keyMapper, merchant, id).stream().findFirst();
    }

    public Optional<ApiKey> activeKey(String merchant, String hash) {
        return sql.query("""
                SELECT * FROM merchant_api_key
                WHERE merchant_id=? AND token_hash=? AND revoked_at IS NULL
                  AND (grace_expires_at IS NULL OR grace_expires_at > clock_timestamp())
                """, keyMapper, merchant, hash).stream().findFirst();
    }

    public List<ApiKey> keys(String merchant) {
        return sql.query("SELECT * FROM merchant_api_key WHERE merchant_id=? ORDER BY created_at, id", keyMapper, merchant);
    }

    public void markRotated(UUID oldKeyId, UUID newKeyId, Instant graceExpiresAt) {
        sql.update("UPDATE merchant_api_key SET replaced_by_id=?, grace_expires_at=? WHERE id=?",
                newKeyId, Timestamp.from(graceExpiresAt), oldKeyId);
    }

    public boolean revoke(String merchant, UUID id) {
        return sql.update("UPDATE merchant_api_key SET revoked_at=COALESCE(revoked_at,now()) WHERE merchant_id=? AND id=?",
                merchant, id) == 1;
    }
}
