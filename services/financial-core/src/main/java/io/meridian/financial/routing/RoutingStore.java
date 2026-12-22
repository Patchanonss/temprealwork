package io.meridian.financial.routing;

import io.meridian.financial.domain.Payment;
import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static io.meridian.financial.routing.ProviderRoute.*;

@Repository
@DependsOn("schemaMigrator")
public class RoutingStore {
    private final JdbcTemplate sql;
    private final RowMapper<Route> routeMapper = (rs, n) -> new Route(
            rs.getString("merchant_id"), rs.getString("currency"),
            Provider.valueOf(rs.getString("provider")), rs.getInt("revision"),
            rs.getTimestamp("updated_at").toInstant());
    private final RowMapper<Assignment> assignmentMapper = (rs, n) -> new Assignment(
            rs.getObject("payment_id", UUID.class), Provider.valueOf(rs.getString("provider")),
            rs.getObject("route_revision", Integer.class), rs.getTimestamp("assigned_at").toInstant());
    private final RowMapper<RoutingRule> ruleMapper = (rs, n) -> new RoutingRule(
            rs.getObject("id", UUID.class), rs.getString("merchant_id"), rs.getString("currency"),
            rs.getInt("priority"), rs.getLong("min_amount_minor"),
            rs.getObject("max_amount_minor") == null ? null : rs.getLong("max_amount_minor"),
            Provider.valueOf(rs.getString("primary_provider")),
            rs.getString("fallback_provider") == null ? null : Provider.valueOf(rs.getString("fallback_provider")),
            rs.getBoolean("enabled"), rs.getTimestamp("created_at").toInstant(),
            rs.getTimestamp("updated_at").toInstant());
    private final RowMapper<RouteAudit> auditMapper = (rs, n) -> new RouteAudit(
            rs.getObject("id", UUID.class), rs.getString("merchant_id"), rs.getString("currency"),
            rs.getString("action"),
            rs.getString("previous_provider") == null ? null : Provider.valueOf(rs.getString("previous_provider")),
            Provider.valueOf(rs.getString("new_provider")),
            rs.getString("fallback_provider") == null ? null : Provider.valueOf(rs.getString("fallback_provider")),
            rs.getObject("revision", Integer.class), rs.getString("actor"),
            rs.getTimestamp("created_at").toInstant());

    public RoutingStore(JdbcTemplate sql) { this.sql = sql; }

    public Route configure(String merchant, String currency, Provider provider) {
        return configure(merchant, currency, provider, "operations");
    }

    public Route configure(String merchant, String currency, Provider provider, String actor) {
        Optional<Route> previous = sql.query(
                "SELECT * FROM merchant_provider_route WHERE merchant_id=? AND currency=?",
                routeMapper, merchant, currency).stream().findFirst();
        Route saved = sql.queryForObject("""
                INSERT INTO merchant_provider_route(merchant_id,currency,provider) VALUES (?,?,?)
                ON CONFLICT(merchant_id,currency) DO UPDATE SET provider=EXCLUDED.provider,revision=merchant_provider_route.revision+1,updated_at=now()
                RETURNING *
                """, routeMapper, merchant, currency, provider.name());
        recordAudit(merchant, currency, "ROUTE_CONFIGURED",
                previous.map(Route::provider).orElse(null), provider, null, saved.revision(), actor);
        return saved;
    }

    public List<Route> routes(String merchant) {
        return sql.query("SELECT * FROM merchant_provider_route WHERE merchant_id=? ORDER BY currency", routeMapper, merchant);
    }

    public RoutingRule createRule(String merchant, String currency, int priority, long minAmountMinor,
                                  Long maxAmountMinor, Provider primaryProvider, Provider fallbackProvider, String actor) {
        RoutingRule rule = sql.queryForObject("""
                INSERT INTO provider_routing_rule(id, merchant_id, currency, priority, min_amount_minor, max_amount_minor,
                                                  primary_provider, fallback_provider, enabled)
                VALUES (?,?,?,?,?,?,?,?,TRUE) RETURNING *
                """, ruleMapper, UUID.randomUUID(), merchant, currency, priority, minAmountMinor, maxAmountMinor,
                primaryProvider.name(), fallbackProvider == null ? null : fallbackProvider.name());
        recordAudit(merchant, currency, "RULE_CREATED", null, primaryProvider, fallbackProvider, priority, actor);
        return rule;
    }

    public List<RoutingRule> rules(String merchant, String currency) {
        if (currency != null && !currency.isBlank()) {
            return sql.query("""
                    SELECT * FROM provider_routing_rule
                    WHERE merchant_id=? AND currency=? AND enabled=TRUE
                    ORDER BY priority ASC, created_at ASC
                    """, ruleMapper, merchant, currency);
        }
        return sql.query("""
                SELECT * FROM provider_routing_rule
                WHERE merchant_id=? AND enabled=TRUE
                ORDER BY currency ASC, priority ASC, created_at ASC
                """, ruleMapper, merchant);
    }

    public boolean deleteRule(String merchant, UUID ruleId, String actor) {
        Optional<RoutingRule> existing = sql.query(
                "SELECT * FROM provider_routing_rule WHERE merchant_id=? AND id=? AND enabled=TRUE",
                ruleMapper, merchant, ruleId).stream().findFirst();
        if (existing.isEmpty()) return false;
        sql.update("UPDATE provider_routing_rule SET enabled=FALSE, updated_at=now() WHERE id=?", ruleId);
        RoutingRule r = existing.get();
        recordAudit(merchant, r.currency(), "RULE_DELETED", r.primaryProvider(), r.primaryProvider(),
                r.fallbackProvider(), r.priority(), actor);
        return true;
    }

    public List<RouteAudit> history(String merchant, String currency, int limit) {
        if (currency != null && !currency.isBlank()) {
            return sql.query("""
                    SELECT * FROM provider_route_audit
                    WHERE merchant_id=? AND currency=?
                    ORDER BY created_at DESC, id DESC LIMIT ?
                    """, auditMapper, merchant, currency, limit);
        }
        return sql.query("""
                SELECT * FROM provider_route_audit
                WHERE merchant_id=?
                ORDER BY created_at DESC, id DESC LIMIT ?
                """, auditMapper, merchant, limit);
    }

    public Resolution resolve(String merchant, String currency, long amountMinor) {
        List<RoutingRule> matching = sql.query("""
                SELECT * FROM provider_routing_rule
                WHERE merchant_id=? AND currency=? AND enabled=TRUE
                  AND min_amount_minor <= ?
                  AND (max_amount_minor IS NULL OR max_amount_minor >= ?)
                ORDER BY priority ASC, created_at ASC
                LIMIT 1
                """, ruleMapper, merchant, currency, amountMinor, amountMinor);
        if (!matching.isEmpty()) {
            RoutingRule rule = matching.get(0);
            return new Resolution(rule.primaryProvider(), rule.fallbackProvider(), rule.priority());
        }
        Optional<Route> route = sql.query(
                "SELECT * FROM merchant_provider_route WHERE merchant_id=? AND currency=?",
                routeMapper, merchant, currency).stream().findFirst();
        if (route.isPresent()) {
            return new Resolution(route.get().provider(), null, route.get().revision());
        }
        return new Resolution(Provider.CARD_SIMULATOR, null, null);
    }

    public void assign(Payment payment) {
        Resolution res = resolve(payment.merchantId(), payment.currency(), payment.amountMinor());
        sql.update("""
                INSERT INTO payment_provider_assignment(payment_id, provider, route_revision)
                VALUES (?,?,?) ON CONFLICT DO NOTHING
                """, payment.id(), res.primaryProvider().name(), res.routeRevision());
    }

    public void reassignOnFailover(Payment payment, Provider previous, Provider fallback) {
        sql.update("""
                INSERT INTO payment_provider_failover(payment_id, failed_provider, provider)
                VALUES (?,?,?) ON CONFLICT (payment_id) DO NOTHING
                """, payment.id(), previous.name(), fallback.name());
        recordAudit(payment.merchantId(), payment.currency(), "FAILOVER_APPLIED", previous, fallback, null, null, "failover");
    }

    public Optional<Provider> fallbackFor(Payment payment, Provider currentPrimary) {
        Resolution res = resolve(payment.merchantId(), payment.currency(), payment.amountMinor());
        if (res.fallbackProvider() != null && res.fallbackProvider() != currentPrimary) {
            return Optional.of(res.fallbackProvider());
        }
        return Optional.empty();
    }

    public Optional<Assignment> assignment(UUID paymentId) {
        return sql.query("""
                SELECT a.payment_id, COALESCE(f.provider, a.provider) AS provider, a.route_revision,
                       COALESCE(f.created_at, a.assigned_at) AS assigned_at
                FROM payment_provider_assignment a
                LEFT JOIN payment_provider_failover f ON f.payment_id = a.payment_id
                WHERE a.payment_id=?
                """, assignmentMapper, paymentId).stream().findFirst();
    }

    public Optional<Assignment> assignment(String merchant, UUID paymentId) {
        return sql.query("""
                SELECT a.payment_id, COALESCE(f.provider, a.provider) AS provider, a.route_revision,
                       COALESCE(f.created_at, a.assigned_at) AS assigned_at
                FROM payment_provider_assignment a
                JOIN payment p ON p.id=a.payment_id
                LEFT JOIN payment_provider_failover f ON f.payment_id = a.payment_id
                WHERE p.merchant_id=? AND a.payment_id=?
                """, assignmentMapper, merchant, paymentId).stream().findFirst();
    }

    public Provider provider(UUID paymentId) {
        return assignment(paymentId).orElseThrow(() -> new IllegalStateException("Missing payment provider assignment")).provider();
    }

    private void recordAudit(String merchant, String currency, String action, Provider previous,
                             Provider next, Provider fallback, Integer revision, String actor) {
        sql.update("""
                INSERT INTO provider_route_audit(id, merchant_id, currency, action, previous_provider,
                                                 new_provider, fallback_provider, revision, actor)
                VALUES (?,?,?,?,?,?,?,?,?)
                """, UUID.randomUUID(), merchant, currency, action,
                previous == null ? null : previous.name(), next.name(),
                fallback == null ? null : fallback.name(), revision,
                actor == null || actor.isBlank() ? "operations" : actor);
    }
}
