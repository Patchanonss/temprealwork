package io.meridian.settlement.settlement;

import io.meridian.settlement.pricing.FeeEngine;
import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@DependsOn("schemaMigrator")
public class SettlementStore {
    public record CapturedPayment(UUID paymentId, String merchantId, String currency, long capturedMinor,
                                  long refundedMinor, UUID settledBatchId, Instant capturedAt) {}
    public record ReservePolicy(String merchantId, String currency, int reserveBps, int holdDays,
                                boolean enabled, String updatedBy, Instant updatedAt) {}
    public record SettlementSchedule(String merchantId, String currency, int cutoffMinutes, long minBatchMinor,
                                     boolean enabled, Instant lastRunAt, Instant nextRunAt, String updatedBy) {}
    public record SettlementBatch(UUID id, String merchantId, String idempotencyKey, String currency,
                                  String triggerType, int paymentCount, long grossMinor,
                                  long interchangeFeeMinor, long processingFeeMinor, long fixedFeeMinor,
                                  long totalFeeMinor, long reserveMinor, long debtRecoveryMinor,
                                  long netAvailableMinor, UUID journalEntryId, String status,
                                  String triggeredBy, Instant createdAt) {}
    public record RollingReserve(UUID id, String merchantId, UUID batchId, String currency, long amountMinor,
                                 int holdDays, String status, Instant releaseAt, UUID holdJournalId,
                                 UUID releaseJournalId, Instant createdAt, Instant releasedAt) {}
    public record ManualHold(UUID id, String merchantId, String currency, long amountMinor, String reason,
                             String status, String placedBy, String releasedBy, String releaseReason,
                             UUID holdJournalId, UUID releaseJournalId, Instant createdAt, Instant releasedAt) {}

    private final JdbcTemplate sql;

    private final RowMapper<FeeEngine.FeeTier> feeMapper = (rs, n) -> new FeeEngine.FeeTier(
            rs.getObject("id", UUID.class), rs.getString("merchant_id"), rs.getString("currency").trim(),
            rs.getInt("interchange_bps"), rs.getInt("processing_bps"), rs.getLong("fixed_fee_minor"),
            rs.getLong("monthly_volume_threshold_minor"), rs.getString("updated_by"),
            rs.getTimestamp("updated_at").toInstant());

    private final RowMapper<CapturedPayment> captureMapper = (rs, n) -> new CapturedPayment(
            rs.getObject("payment_id", UUID.class), rs.getString("merchant_id"), rs.getString("currency").trim(),
            rs.getLong("captured_minor"), rs.getLong("refunded_minor"),
            rs.getObject("settled_batch_id", UUID.class), rs.getTimestamp("captured_at").toInstant());

    private final RowMapper<ReservePolicy> reservePolicyMapper = (rs, n) -> new ReservePolicy(
            rs.getString("merchant_id"), rs.getString("currency").trim(), rs.getInt("reserve_bps"),
            rs.getInt("hold_days"), rs.getBoolean("enabled"), rs.getString("updated_by"),
            rs.getTimestamp("updated_at").toInstant());

    private final RowMapper<SettlementSchedule> scheduleMapper = (rs, n) -> new SettlementSchedule(
            rs.getString("merchant_id"), rs.getString("currency").trim(), rs.getInt("cutoff_minutes"),
            rs.getLong("min_batch_minor"), rs.getBoolean("enabled"),
            rs.getTimestamp("last_run_at") == null ? null : rs.getTimestamp("last_run_at").toInstant(),
            rs.getTimestamp("next_run_at").toInstant(), rs.getString("updated_by"));

    private final RowMapper<SettlementBatch> batchMapper = (rs, n) -> new SettlementBatch(
            rs.getObject("id", UUID.class), rs.getString("merchant_id"), rs.getString("idempotency_key"),
            rs.getString("currency").trim(), rs.getString("trigger_type"), rs.getInt("payment_count"),
            rs.getLong("gross_minor"), rs.getLong("interchange_fee_minor"), rs.getLong("processing_fee_minor"),
            rs.getLong("fixed_fee_minor"), rs.getLong("total_fee_minor"), rs.getLong("reserve_minor"),
            rs.getLong("debt_recovery_minor"), rs.getLong("net_available_minor"),
            rs.getObject("journal_entry_id", UUID.class), rs.getString("status"),
            rs.getString("triggered_by"), rs.getTimestamp("created_at").toInstant());

    private final RowMapper<RollingReserve> reserveMapper = (rs, n) -> new RollingReserve(
            rs.getObject("id", UUID.class), rs.getString("merchant_id"), rs.getObject("batch_id", UUID.class),
            rs.getString("currency").trim(), rs.getLong("amount_minor"), rs.getInt("hold_days"),
            rs.getString("status"), rs.getTimestamp("release_at").toInstant(),
            rs.getObject("hold_journal_id", UUID.class), rs.getObject("release_journal_id", UUID.class),
            rs.getTimestamp("created_at").toInstant(),
            rs.getTimestamp("released_at") == null ? null : rs.getTimestamp("released_at").toInstant());

    private final RowMapper<ManualHold> holdMapper = (rs, n) -> new ManualHold(
            rs.getObject("id", UUID.class), rs.getString("merchant_id"), rs.getString("currency").trim(),
            rs.getLong("amount_minor"), rs.getString("reason"), rs.getString("status"),
            rs.getString("placed_by"), rs.getString("released_by"), rs.getString("release_reason"),
            rs.getObject("hold_journal_id", UUID.class), rs.getObject("release_journal_id", UUID.class),
            rs.getTimestamp("created_at").toInstant(),
            rs.getTimestamp("released_at") == null ? null : rs.getTimestamp("released_at").toInstant());

    public SettlementStore(JdbcTemplate sql) {
        this.sql = sql;
    }

    public boolean insertCapture(UUID paymentId, String merchantId, String currency, long capturedMinor, Instant capturedAt) {
        return sql.update("""
                INSERT INTO captured_payment_projection(payment_id, merchant_id, currency, captured_minor, captured_at)
                VALUES (?, ?, ?, ?, ?) ON CONFLICT(payment_id) DO NOTHING
                """, paymentId, merchantId, currency, capturedMinor, Timestamp.from(capturedAt)) == 1;
    }

    public Optional<CapturedPayment> findCapture(String merchantId, UUID paymentId, boolean lock) {
        return sql.query("SELECT * FROM captured_payment_projection WHERE merchant_id=? AND payment_id=?" + (lock ? " FOR UPDATE" : ""),
                captureMapper, merchantId, paymentId).stream().findFirst();
    }

    public List<CapturedPayment> eligibleCaptures(String merchantId, String currency, int limit) {
        return sql.query("""
                SELECT * FROM captured_payment_projection
                WHERE merchant_id=? AND currency=? AND settled_batch_id IS NULL AND captured_minor > refunded_minor
                ORDER BY captured_at, payment_id LIMIT ? FOR UPDATE
                """, captureMapper, merchantId, currency, limit);
    }

    public void markCaptureSettled(UUID paymentId, UUID batchId) {
        sql.update("UPDATE captured_payment_projection SET settled_batch_id=? WHERE payment_id=?", batchId, paymentId);
    }

    public long monthlyVolume(String merchantId, String currency) {
        return sql.queryForObject("""
                SELECT COALESCE(sum(gross_minor), 0) FROM settlement_batch
                WHERE merchant_id=? AND currency=? AND created_at >= date_trunc('month', now())
                """, Long.class, merchantId, currency);
    }

    public FeeEngine.FeeTier saveFeeTier(FeeEngine.FeeTier t) {
        return sql.queryForObject("""
                INSERT INTO fee_schedule(id, merchant_id, currency, interchange_bps, processing_bps,
                    fixed_fee_minor, monthly_volume_threshold_minor, updated_by, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, now())
                ON CONFLICT(merchant_id, currency, monthly_volume_threshold_minor) DO UPDATE SET
                    interchange_bps=EXCLUDED.interchange_bps,
                    processing_bps=EXCLUDED.processing_bps,
                    fixed_fee_minor=EXCLUDED.fixed_fee_minor,
                    updated_by=EXCLUDED.updated_by,
                    updated_at=now()
                RETURNING *
                """, feeMapper, t.id() == null ? UUID.randomUUID() : t.id(), t.merchantId(), t.currency(),
                t.interchangeBps(), t.processingBps(), t.fixedFeeMinor(), t.monthlyVolumeThresholdMinor(), t.updatedBy());
    }

    public List<FeeEngine.FeeTier> feeTiers(String merchantId, String currency) {
        return sql.query("""
                SELECT * FROM fee_schedule WHERE merchant_id=? AND currency=?
                ORDER BY monthly_volume_threshold_minor ASC
                """, feeMapper, merchantId, currency);
    }

    public ReservePolicy saveReservePolicy(String merchantId, String currency, int reserveBps,
                                           int holdDays, boolean enabled, String actorId) {
        return sql.queryForObject("""
                INSERT INTO reserve_policy(merchant_id, currency, reserve_bps, hold_days, enabled, updated_by, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, now())
                ON CONFLICT(merchant_id, currency) DO UPDATE SET
                    reserve_bps=EXCLUDED.reserve_bps,
                    hold_days=EXCLUDED.hold_days,
                    enabled=EXCLUDED.enabled,
                    updated_by=EXCLUDED.updated_by,
                    updated_at=now()
                RETURNING *
                """, reservePolicyMapper, merchantId, currency, reserveBps, holdDays, enabled, actorId);
    }

    public Optional<ReservePolicy> reservePolicy(String merchantId, String currency) {
        return sql.query("SELECT * FROM reserve_policy WHERE merchant_id=? AND currency=?",
                reservePolicyMapper, merchantId, currency).stream().findFirst();
    }

    public SettlementSchedule saveSchedule(String merchantId, String currency, int cutoffMinutes,
                                             long minBatchMinor, boolean enabled, String actorId) {
        return sql.queryForObject("""
                INSERT INTO settlement_schedule(merchant_id, currency, cutoff_minutes, min_batch_minor, enabled, next_run_at, updated_by)
                VALUES (?, ?, ?, ?, ?, now() + make_interval(mins => ?), ?)
                ON CONFLICT(merchant_id, currency) DO UPDATE SET
                    cutoff_minutes=EXCLUDED.cutoff_minutes,
                    min_batch_minor=EXCLUDED.min_batch_minor,
                    enabled=EXCLUDED.enabled,
                    updated_by=EXCLUDED.updated_by
                RETURNING *
                """, scheduleMapper, merchantId, currency, cutoffMinutes, minBatchMinor, enabled, cutoffMinutes, actorId);
    }

    public Optional<SettlementSchedule> schedule(String merchantId, String currency) {
        return sql.query("SELECT * FROM settlement_schedule WHERE merchant_id=? AND currency=?",
                scheduleMapper, merchantId, currency).stream().findFirst();
    }

    public List<SettlementSchedule> dueSchedules(int limit) {
        return sql.query("""
                SELECT * FROM settlement_schedule WHERE enabled=TRUE AND next_run_at <= now()
                ORDER BY next_run_at LIMIT ?
                """, scheduleMapper, limit);
    }

    public void advanceSchedule(String merchantId, String currency, int cutoffMinutes) {
        sql.update("""
                UPDATE settlement_schedule SET last_run_at=now(), next_run_at=now() + make_interval(mins => ?)
                WHERE merchant_id=? AND currency=?
                """, cutoffMinutes, merchantId, currency);
    }

    public Optional<SettlementBatch> batchByKey(String merchantId, String key) {
        return sql.query("SELECT * FROM settlement_batch WHERE merchant_id=? AND idempotency_key=?",
                batchMapper, merchantId, key).stream().findFirst();
    }

    public SettlementBatch insertBatch(UUID id, String merchantId, String key, String currency, String triggerType,
                                       int count, long gross, FeeEngine.FeeBreakdown fee, long reserveMinor,
                                       long debtRecoveryMinor, long netAvailableMinor, UUID journalId, String actorId) {
        return sql.queryForObject("""
                INSERT INTO settlement_batch(id, merchant_id, idempotency_key, currency, trigger_type, payment_count,
                    gross_minor, interchange_fee_minor, processing_fee_minor, fixed_fee_minor, total_fee_minor,
                    reserve_minor, debt_recovery_minor, net_available_minor, journal_entry_id, status, triggered_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'COMPLETED', ?) RETURNING *
                """, batchMapper, id, merchantId, key, currency, triggerType, count, gross,
                fee.interchangeFeeMinor(), fee.processingFeeMinor(), fee.fixedFeeMinor(), fee.totalFeeMinor(),
                reserveMinor, debtRecoveryMinor, netAvailableMinor, journalId, actorId);
    }

    public void insertBatchItem(UUID batchId, UUID paymentId, long amountMinor) {
        sql.update("INSERT INTO settlement_batch_item(batch_id, payment_id, amount_minor) VALUES (?, ?, ?)",
                batchId, paymentId, amountMinor);
    }

    public List<SettlementBatch> batches(String merchantId, int limit) {
        return sql.query("SELECT * FROM settlement_batch WHERE merchant_id=? ORDER BY created_at DESC LIMIT ?",
                batchMapper, merchantId, limit);
    }

    public RollingReserve insertReserve(UUID batchId, String merchantId, String currency, long amountMinor,
                                        int holdDays, Instant releaseAt, UUID journalId) {
        return sql.queryForObject("""
                INSERT INTO rolling_reserve(id, merchant_id, batch_id, currency, amount_minor, hold_days, status, release_at, hold_journal_id)
                VALUES (?, ?, ?, ?, ?, ?, 'HELD', ?, ?) RETURNING *
                """, reserveMapper, UUID.randomUUID(), merchantId, batchId, currency, amountMinor, holdDays,
                Timestamp.from(releaseAt), journalId);
    }

    public List<RollingReserve> reserves(String merchantId, int limit) {
        return sql.query("SELECT * FROM rolling_reserve WHERE merchant_id=? ORDER BY created_at DESC LIMIT ?",
                reserveMapper, merchantId, limit);
    }

    public List<RollingReserve> dueReserves(String merchantId, int limit) {
        if (merchantId != null) {
            return sql.query("""
                    SELECT * FROM rolling_reserve WHERE merchant_id=? AND status='HELD' AND release_at <= now()
                    ORDER BY release_at LIMIT ? FOR UPDATE SKIP LOCKED
                    """, reserveMapper, merchantId, limit);
        }
        return sql.query("""
                SELECT * FROM rolling_reserve WHERE status='HELD' AND release_at <= now()
                ORDER BY release_at LIMIT ? FOR UPDATE SKIP LOCKED
                """, reserveMapper, limit);
    }

    public RollingReserve markReserveReleased(UUID reserveId, UUID releaseJournalId) {
        return sql.queryForObject("""
                UPDATE rolling_reserve SET status='RELEASED', released_at=now(), release_journal_id=?
                WHERE id=? RETURNING *
                """, reserveMapper, releaseJournalId, reserveId);
    }

    public ManualHold insertHold(String merchantId, String currency, long amountMinor, String reason,
                                 String actorId, UUID journalId) {
        return sql.queryForObject("""
                INSERT INTO manual_hold(id, merchant_id, currency, amount_minor, reason, status, placed_by, hold_journal_id)
                VALUES (?, ?, ?, ?, ?, 'ACTIVE', ?, ?) RETURNING *
                """, holdMapper, UUID.randomUUID(), merchantId, currency, amountMinor, reason, actorId, journalId);
    }

    public Optional<ManualHold> findHold(String merchantId, UUID holdId, boolean lock) {
        return sql.query("SELECT * FROM manual_hold WHERE merchant_id=? AND id=?" + (lock ? " FOR UPDATE" : ""),
                holdMapper, merchantId, holdId).stream().findFirst();
    }

    public ManualHold releaseHold(UUID holdId, String actorId, String reason, UUID journalId) {
        return sql.queryForObject("""
                UPDATE manual_hold SET status='RELEASED', released_by=?, release_reason=?,
                    released_at=now(), release_journal_id=?
                WHERE id=? RETURNING *
                """, holdMapper, actorId, reason, journalId, holdId);
    }

    public List<ManualHold> holds(String merchantId, int limit) {
        return sql.query("SELECT * FROM manual_hold WHERE merchant_id=? ORDER BY created_at DESC LIMIT ?",
                holdMapper, merchantId, limit);
    }

    public long totalReservedForBatch(UUID batchId) {
        return sql.queryForObject("""
                SELECT COALESCE(sum(amount_minor), 0) FROM rolling_reserve WHERE batch_id=? AND status='HELD'
                """, Long.class, batchId);
    }
}
