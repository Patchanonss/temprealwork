package io.meridian.merchant.kyc;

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
public class KycStore {
    private final JdbcTemplate sql;

    private final RowMapper<KycModels.CountryRule> ruleMapper = (rs, n) -> new KycModels.CountryRule(
            rs.getString("country").trim(),
            List.copyOf(Arrays.asList((String[]) rs.getArray("required_documents").getArray())),
            rs.getBoolean("require_tax_id"),
            rs.getInt("max_document_age_days"),
            rs.getBoolean("enforce_on_approve"),
            rs.getString("notes"),
            rs.getTimestamp("updated_at").toInstant());

    private final RowMapper<KycModels.Document> docMapper = (rs, n) -> new KycModels.Document(
            rs.getObject("id", UUID.class),
            rs.getString("merchant_id"),
            rs.getString("document_type"),
            rs.getString("reference_number"),
            rs.getString("issuing_country").trim(),
            rs.getString("storage_uri"),
            rs.getTimestamp("issued_at").toInstant(),
            rs.getTimestamp("expires_at") == null ? null : rs.getTimestamp("expires_at").toInstant(),
            KycModels.DocumentStatus.valueOf(rs.getString("status")),
            rs.getString("reviewer_id"),
            rs.getString("review_reason"),
            rs.getTimestamp("submitted_at").toInstant(),
            rs.getTimestamp("reviewed_at") == null ? null : rs.getTimestamp("reviewed_at").toInstant());

    public KycStore(JdbcTemplate sql) {
        this.sql = sql;
    }

    public List<KycModels.CountryRule> listRules() {
        return sql.query("SELECT * FROM kyc_country_rule ORDER BY country", ruleMapper);
    }

    public Optional<KycModels.CountryRule> findRule(String country) {
        return sql.query("SELECT * FROM kyc_country_rule WHERE country=?", ruleMapper, country).stream().findFirst();
    }

    public KycModels.CountryRule saveRule(String country, List<String> requiredDocuments, boolean requireTaxId,
                                          int maxAgeDays, boolean enforceOnApprove, String notes) {
        return sql.queryForObject("""
                INSERT INTO kyc_country_rule(country, required_documents, require_tax_id, max_document_age_days, enforce_on_approve, notes, updated_at)
                VALUES (?, string_to_array(?, ','), ?, ?, ?, ?, now())
                ON CONFLICT(country) DO UPDATE SET
                    required_documents=EXCLUDED.required_documents,
                    require_tax_id=EXCLUDED.require_tax_id,
                    max_document_age_days=EXCLUDED.max_document_age_days,
                    enforce_on_approve=EXCLUDED.enforce_on_approve,
                    notes=EXCLUDED.notes,
                    updated_at=now()
                RETURNING *
                """, ruleMapper, country, String.join(",", requiredDocuments), requireTaxId, maxAgeDays, enforceOnApprove, notes);
    }

    public KycModels.Document insertDocument(String merchantId, String documentType, String referenceNumber,
                                             String issuingCountry, String storageUri, Instant issuedAt, Instant expiresAt) {
        return sql.queryForObject("""
                INSERT INTO kyc_document(id, merchant_id, document_type, reference_number, issuing_country, storage_uri, issued_at, expires_at, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'SUBMITTED') RETURNING *
                """, docMapper, UUID.randomUUID(), merchantId, documentType, referenceNumber, issuingCountry, storageUri,
                Timestamp.from(issuedAt), expiresAt == null ? null : Timestamp.from(expiresAt));
    }

    public List<KycModels.Document> documents(String merchantId) {
        return sql.query("SELECT * FROM kyc_document WHERE merchant_id=? ORDER BY submitted_at DESC, id", docMapper, merchantId);
    }

    public Optional<KycModels.Document> findDocument(String merchantId, UUID documentId, boolean lock) {
        return sql.query("SELECT * FROM kyc_document WHERE merchant_id=? AND id=?" + (lock ? " FOR UPDATE" : ""),
                docMapper, merchantId, documentId).stream().findFirst();
    }

    public KycModels.Document reviewDocument(UUID documentId, KycModels.DocumentStatus status, String reviewerId, String reason) {
        return sql.queryForObject("""
                UPDATE kyc_document SET status=?, reviewer_id=?, review_reason=?, reviewed_at=now()
                WHERE id=? RETURNING *
                """, docMapper, status.name(), reviewerId, reason, documentId);
    }
}
