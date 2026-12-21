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
    private final RowMapper<Route> routeMapper=(rs,n)->new Route(rs.getString("merchant_id"),rs.getString("currency"),
            Provider.valueOf(rs.getString("provider")),rs.getInt("revision"),rs.getTimestamp("updated_at").toInstant());
    private final RowMapper<Assignment> assignmentMapper=(rs,n)->new Assignment(rs.getObject("payment_id",UUID.class),
            Provider.valueOf(rs.getString("provider")),rs.getObject("route_revision",Integer.class),rs.getTimestamp("assigned_at").toInstant());

    public RoutingStore(JdbcTemplate sql) { this.sql=sql; }

    public Route configure(String merchant,String currency,Provider provider) {
        return sql.queryForObject("""
                INSERT INTO merchant_provider_route(merchant_id,currency,provider) VALUES (?,?,?)
                ON CONFLICT(merchant_id,currency) DO UPDATE SET provider=EXCLUDED.provider,revision=merchant_provider_route.revision+1,updated_at=now()
                RETURNING *
                """,routeMapper,merchant,currency,provider.name());
    }

    public List<Route> routes(String merchant) {
        return sql.query("SELECT * FROM merchant_provider_route WHERE merchant_id=? ORDER BY currency",routeMapper,merchant);
    }

    public void assign(Payment payment) {
        sql.update("""
                INSERT INTO payment_provider_assignment(payment_id,provider,route_revision)
                SELECT p.id,COALESCE(r.provider,'CARD_SIMULATOR'),r.revision FROM payment p
                    LEFT JOIN merchant_provider_route r ON r.merchant_id=p.merchant_id AND r.currency=p.currency
                WHERE p.id=? ON CONFLICT DO NOTHING
                """,payment.id());
    }

    public Optional<Assignment> assignment(UUID paymentId) {
        return sql.query("SELECT * FROM payment_provider_assignment WHERE payment_id=?",assignmentMapper,paymentId).stream().findFirst();
    }

    public Optional<Assignment> assignment(String merchant,UUID paymentId) {
        return sql.query("""
                SELECT a.* FROM payment_provider_assignment a JOIN payment p ON p.id=a.payment_id
                WHERE p.merchant_id=? AND a.payment_id=?
                """,assignmentMapper,merchant,paymentId).stream().findFirst();
    }

    public Provider provider(UUID paymentId) {
        return assignment(paymentId).orElseThrow(()->new IllegalStateException("Missing payment provider assignment")).provider();
    }
}
