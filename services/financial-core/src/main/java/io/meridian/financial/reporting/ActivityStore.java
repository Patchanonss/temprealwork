package io.meridian.financial.reporting;

import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.math.BigInteger;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Repository
@DependsOn("schemaMigrator")
public class ActivityStore {
    public record Cursor(Instant occurredAt,UUID journalId) {}
    public record Total(FinancialActivity.Type type,long count,BigInteger amountMinor,BigInteger feeMinor) {}
    public record Dashboard(long riskReviews,long openDisputes,long overdueDisputes,long reconciliationExceptions,long pendingMovements) {}
    public record PostedBalance(BigInteger pendingMinor,BigInteger availableMinor,BigInteger disputeDebtMinor) {}
    private final JdbcTemplate sql;

    private final RowMapper<FinancialActivity> row=(rs,n)->new FinancialActivity(rs.getObject("journal_id",UUID.class),
            rs.getObject("reference",UUID.class),FinancialActivity.Type.valueOf(rs.getString("type")),
            rs.getLong("amount_minor"),rs.getLong("fee_minor"),rs.getTimestamp("occurred_at").toInstant(),rs.getObject("payment_id",UUID.class));

    public ActivityStore(JdbcTemplate sql) { this.sql=sql; }

    public List<FinancialActivity> activity(String merchant,ReportPeriod period,Cursor cursor,int limit) {
        String base="SELECT * FROM financial_activity WHERE merchant_id=? AND currency=? AND occurred_at>=? AND occurred_at<?";
        Timestamp from=Timestamp.from(period.from()),to=Timestamp.from(period.to());
        if (cursor==null) return sql.query(base+" ORDER BY occurred_at,journal_id LIMIT ?",row,merchant,period.currency(),from,to,limit);
        return sql.query(base+" AND (occurred_at,journal_id)>(?,?) ORDER BY occurred_at,journal_id LIMIT ?",row,
                merchant,period.currency(),from,to,Timestamp.from(cursor.occurredAt()),cursor.journalId(),limit);
    }

    public List<FinancialActivity> reconciliationActivity(String merchant,ReportPeriod period,String types,int limit) {
        return sql.query("""
                SELECT * FROM financial_activity WHERE merchant_id=? AND currency=? AND occurred_at>=? AND occurred_at<?
                    AND type=ANY(string_to_array(?,',')) ORDER BY occurred_at,journal_id LIMIT ?
                """,row,merchant,period.currency(),Timestamp.from(period.from()),Timestamp.from(period.to()),types,limit);
    }

    public List<Total> totals(String merchant,ReportPeriod period) {
        return sql.query("""
                SELECT type,count(*) AS count,COALESCE(SUM(amount_minor),0) AS amount,COALESCE(SUM(fee_minor),0) AS fee
                FROM financial_activity WHERE merchant_id=? AND currency=? AND occurred_at>=? AND occurred_at<?
                GROUP BY type ORDER BY type
                """,(rs,n)->new Total(FinancialActivity.Type.valueOf(rs.getString("type")),rs.getLong("count"),
                rs.getBigDecimal("amount").toBigIntegerExact(),rs.getBigDecimal("fee").toBigIntegerExact()),
                merchant,period.currency(),Timestamp.from(period.from()),Timestamp.from(period.to()));
    }

    public PostedBalance balanceAt(String merchant,String currency,Instant cutoff) {
        String pending="MERCHANT_PAYABLE:"+merchant,available="MERCHANT_AVAILABLE:"+merchant,debt="MERCHANT_DISPUTE_RECEIVABLE:"+merchant;
        return sql.queryForObject("""
                SELECT COALESCE(SUM(CASE WHEN p.side='CREDIT' THEN p.amount_minor ELSE -p.amount_minor END) FILTER(WHERE p.account=?),0) AS pending,
                    COALESCE(SUM(CASE WHEN p.side='CREDIT' THEN p.amount_minor ELSE -p.amount_minor END) FILTER(WHERE p.account=?),0) AS available,
                    COALESCE(SUM(CASE WHEN p.side='DEBIT' THEN p.amount_minor ELSE -p.amount_minor END) FILTER(WHERE p.account=?),0) AS debt
                FROM journal_posting p JOIN journal_entry e ON e.id=p.entry_id
                WHERE e.currency=? AND e.created_at<? AND p.account IN (?,?,?)
                """,(rs,n)->new PostedBalance(rs.getBigDecimal("pending").toBigIntegerExact(),
                rs.getBigDecimal("available").toBigIntegerExact(),rs.getBigDecimal("debt").toBigIntegerExact()),
                pending,available,debt,currency,Timestamp.from(cutoff),pending,available,debt);
    }

    public Dashboard dashboard(String merchant,String currency) {
        return sql.queryForObject("""
                SELECT
                  (SELECT count(*) FROM risk_assessment WHERE merchant_id=? AND currency=? AND status='REVIEW') AS risk_reviews,
                  (SELECT count(*) FROM dispute_case WHERE merchant_id=? AND currency=? AND status IN ('OPEN','EVIDENCE_SUBMITTED')) AS open_disputes,
                  (SELECT count(*) FROM dispute_case WHERE merchant_id=? AND currency=? AND status='OPEN' AND deadline<=now()) AS overdue,
                  (SELECT count(*) FROM reconciliation_exception e JOIN reconciliation_run r ON r.id=e.run_id
                    WHERE r.merchant_id=? AND r.currency=? AND e.status<>'RESOLVED') AS exceptions,
                  (SELECT count(*) FROM money_movement WHERE merchant_id=? AND currency=? AND status='PENDING') AS pending
                """,(rs,n)->new Dashboard(rs.getLong("risk_reviews"),rs.getLong("open_disputes"),rs.getLong("overdue"),
                rs.getLong("exceptions"),rs.getLong("pending")),merchant,currency,merchant,currency,merchant,currency,merchant,currency,merchant,currency);
    }
}
