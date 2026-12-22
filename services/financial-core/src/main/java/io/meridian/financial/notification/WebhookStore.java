package io.meridian.financial.notification;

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

import static io.meridian.financial.notification.WebhookModels.*;

@Repository
@DependsOn("schemaMigrator")
public class WebhookStore {
    private enum Source { PAYMENT, MOVEMENT, DISPUTE, RISK }
    private record Event(UUID id,Source source,String merchant,String type,String payload,Instant occurredAt) {}
    public record Claimed(Delivery delivery,UUID leaseToken,Instant leaseExpiresAt,boolean subscriptionActive) {}
    public record DeliveryCursor(Instant createdAt,UUID id) {}
    private final JdbcTemplate sql;

    private static Instant instant(java.sql.ResultSet rs,String name) throws java.sql.SQLException {
        Timestamp timestamp=rs.getTimestamp(name);
        return timestamp==null?null:timestamp.toInstant();
    }
    private final RowMapper<Subscription> subscriptionMapper=(rs,n)->new Subscription(rs.getObject("id",UUID.class),
            rs.getString("merchant_id"),rs.getString("name"),rs.getString("target_url"),
            List.copyOf(Arrays.asList((String[])rs.getArray("event_types").getArray())),rs.getBoolean("active"),
            instant(rs,"created_at"),instant(rs,"disabled_at"));
    private final RowMapper<Delivery> deliveryMapper=(rs,n)->new Delivery(rs.getObject("id",UUID.class),
            rs.getObject("subscription_id",UUID.class),rs.getObject("event_id",UUID.class),rs.getString("event_type"),
            Status.valueOf(rs.getString("status")),rs.getInt("attempt_count"),rs.getInt("cycle_attempts"),
            instant(rs,"next_attempt_at"),rs.getObject("last_status_code",Integer.class),rs.getString("last_error"),
            instant(rs,"delivered_at"),instant(rs,"created_at"));
    private final String deliveryQuery="""
            SELECT d.*,e.event_type,s.active AS subscription_active FROM webhook_delivery d
            JOIN notification_event e ON e.id=d.event_id JOIN webhook_subscription s ON s.id=d.subscription_id
            """;

    public WebhookStore(JdbcTemplate sql) { this.sql=sql; }

    public Optional<Subscription> create(String merchant,String name,String url,List<String> types,String secret) {
        return sql.query("""
                INSERT INTO webhook_subscription(id,merchant_id,name,target_url,event_types,signing_secret)
                VALUES (?,?,?,?,string_to_array(?,','),?) ON CONFLICT(merchant_id,name) DO NOTHING RETURNING *
                """,subscriptionMapper,UUID.randomUUID(),merchant,name,url,String.join(",",types),secret).stream().findFirst();
    }
    public List<Subscription> subscriptions(String merchant) {
        return sql.query("SELECT * FROM webhook_subscription WHERE merchant_id=? ORDER BY created_at,id",subscriptionMapper,merchant);
    }
    public Optional<Subscription> subscription(String merchant,UUID id,boolean lock) {
        return sql.query("SELECT * FROM webhook_subscription WHERE merchant_id=? AND id=?"+(lock?" FOR UPDATE":""),
                subscriptionMapper,merchant,id).stream().findFirst();
    }
    public void disable(UUID id) {
        sql.update("UPDATE webhook_subscription SET active=false,disabled_at=COALESCE(disabled_at,clock_timestamp()) WHERE id=?",id);
        sql.update("""
                UPDATE webhook_delivery SET status='CANCELED',updated_at=now()
                WHERE subscription_id=? AND status IN ('QUEUED','RETRYING')
                """,id);
    }
    public List<Delivery> deliveries(UUID subscription,int limit) {
        return deliveries(subscription,null,null,null,null,limit);
    }
    public List<Delivery> deliveries(UUID subscription,Status status,Instant from,Instant to,DeliveryCursor cursor,int limit) {
        StringBuilder q=new StringBuilder(deliveryQuery).append(" WHERE d.subscription_id=?");
        java.util.List<Object> args=new java.util.ArrayList<>();
        args.add(subscription);
        if (status!=null) { q.append(" AND d.status=?"); args.add(status.name()); }
        if (from!=null) { q.append(" AND d.created_at>=?"); args.add(Timestamp.from(from)); }
        if (to!=null) { q.append(" AND d.created_at<?"); args.add(Timestamp.from(to)); }
        if (cursor!=null) {
            q.append(" AND (d.created_at,d.id)<(?,?)");
            args.add(Timestamp.from(cursor.createdAt()));
            args.add(cursor.id());
        }
        q.append(" ORDER BY d.created_at DESC,d.id DESC LIMIT ?");
        args.add(limit);
        return sql.query(q.toString(),deliveryMapper,args.toArray());
    }
    public List<Attempt> attempts(UUID delivery) {
        return sql.query("SELECT * FROM webhook_attempt WHERE delivery_id=? ORDER BY attempt_number",(rs,n)->
                new Attempt(rs.getInt("attempt_number"),instant(rs,"started_at"),instant(rs,"finished_at"),
                        rs.getString("outcome"),rs.getObject("status_code",Integer.class),rs.getString("error")),delivery);
    }
    public Optional<Claimed> delivery(UUID id,boolean lock) {
        return sql.query(deliveryQuery+" WHERE d.id=?"+(lock?" FOR UPDATE OF d":""),(rs,n)->
                new Claimed(deliveryMapper.mapRow(rs,n),rs.getObject("lease_token",UUID.class),
                        instant(rs,"lease_expires_at"),rs.getBoolean("subscription_active")),id).stream().findFirst();
    }

    public void materialize(int limit) {
        publish(Source.PAYMENT,"""
                SELECT e.id,p.merchant_id,e.event_type,e.payload::text,e.created_at FROM financial_event e
                JOIN payment p ON p.id=e.payment_id WHERE e.published_at IS NULL
                ORDER BY e.created_at,e.id LIMIT ? FOR UPDATE OF e SKIP LOCKED
                """,limit);
        publish(Source.MOVEMENT,"""
                SELECT e.id,m.merchant_id,e.event_type,e.payload::text,e.created_at FROM movement_event e
                JOIN money_movement m ON m.id=e.movement_id WHERE e.published_at IS NULL
                ORDER BY e.created_at,e.id LIMIT ? FOR UPDATE OF e SKIP LOCKED
                """,limit);
        publish(Source.DISPUTE,"""
                SELECT e.id,d.merchant_id,e.event_type,
                  jsonb_build_object('disputeId',d.id,'paymentId',d.payment_id,'amountMinor',d.amount_minor,
                    'currency',d.currency,'deadline',d.deadline,'reason',e.reason)::text AS payload,e.created_at
                FROM dispute_event e JOIN dispute_case d ON d.id=e.dispute_id WHERE e.published_at IS NULL
                ORDER BY e.created_at,e.id LIMIT ? FOR UPDATE OF e SKIP LOCKED
                """,limit);
        publish(Source.RISK,"""
                SELECT e.id,a.merchant_id,'risk.'||lower(e.status) AS event_type,
                  jsonb_build_object('assessmentId',a.id,'paymentId',a.payment_id,'amountMinor',a.amount_minor,
                    'currency',a.currency,'status',e.status,'reason',e.reason)::text AS payload,e.created_at
                FROM risk_review_event e JOIN risk_assessment a ON a.id=e.assessment_id WHERE e.published_at IS NULL
                ORDER BY e.created_at,e.id LIMIT ? FOR UPDATE OF e SKIP LOCKED
                """,limit);
    }

    private void publish(Source source,String query,int limit) {
        List<Event> events=sql.query(query,(rs,n)->new Event(rs.getObject("id",UUID.class),source,rs.getString("merchant_id"),
                rs.getString("event_type"),rs.getString("payload"),instant(rs,"created_at")),limit);
        for (Event event:events) {
            sql.update("INSERT INTO notification_event(id,source,merchant_id,event_type,payload,occurred_at) VALUES (?,?,?,?,CAST(? AS jsonb),?) ON CONFLICT DO NOTHING",
                    event.id(),source.name(),event.merchant(),event.type(),event.payload(),Timestamp.from(event.occurredAt()));
            sql.update("""
                    INSERT INTO webhook_delivery(id,event_id,subscription_id,status)
                    SELECT gen_random_uuid(),?,s.id,'QUEUED' FROM webhook_subscription s
                    WHERE s.merchant_id=? AND s.active AND s.created_at<=? AND (?=ANY(s.event_types) OR '*'=ANY(s.event_types))
                    ON CONFLICT(event_id,subscription_id) DO NOTHING
                    """,event.id(),event.merchant(),Timestamp.from(event.occurredAt()),event.type());
            String table=switch(source) {
                case PAYMENT -> "financial_event";
                case MOVEMENT -> "movement_event";
                case DISPUTE -> "dispute_event";
                case RISK -> "risk_review_event";
            };
            sql.update("UPDATE "+table+" SET published_at=now() WHERE id=?",event.id());
        }
    }

    public List<UUID> due(int limit) {
        return sql.query("""
                SELECT d.id FROM webhook_delivery d JOIN webhook_subscription s ON s.id=d.subscription_id
                WHERE (d.status IN ('QUEUED','RETRYING') AND d.next_attempt_at<=now() AND s.active)
                   OR (d.status='IN_FLIGHT' AND d.lease_expires_at<=now())
                ORDER BY d.next_attempt_at,d.created_at,d.id LIMIT ? FOR UPDATE OF d SKIP LOCKED
                """,(rs,n)->rs.getObject("id",UUID.class),limit);
    }
    public void finishExpired(Claimed previous) {
        sql.update("""
                UPDATE webhook_attempt SET finished_at=now(),outcome='LEASE_EXPIRED',error='Delivery lease expired'
                WHERE delivery_id=? AND lease_token=? AND finished_at IS NULL
                """,previous.delivery().id(),previous.leaseToken());
    }
    public void lease(UUID id,UUID token,int seconds) {
        int attempt=sql.queryForObject("""
                UPDATE webhook_delivery SET status='IN_FLIGHT',attempt_count=attempt_count+1,cycle_attempts=cycle_attempts+1,
                    lease_token=?,lease_expires_at=now()+make_interval(secs=>?),updated_at=now()
                WHERE id=? RETURNING attempt_count
                """,Integer.class,token,seconds,id);
        sql.update("INSERT INTO webhook_attempt(delivery_id,attempt_number,lease_token) VALUES (?,?,?)",id,attempt,token);
    }
    public Lease leasePayload(UUID id) {
        return sql.queryForObject("""
                SELECT d.id,d.lease_token,d.event_id,e.event_type,s.target_url,s.signing_secret,d.attempt_count,
                jsonb_build_object('id',e.id,'type',e.event_type,'merchantId',e.merchant_id,
                    'occurredAt',e.occurred_at,'data',e.payload)::text AS body
                FROM webhook_delivery d JOIN notification_event e ON e.id=d.event_id
                JOIN webhook_subscription s ON s.id=d.subscription_id WHERE d.id=?
                """,(rs,n)->new Lease(rs.getObject("id",UUID.class),rs.getObject("lease_token",UUID.class),
                rs.getObject("event_id",UUID.class),rs.getString("event_type"),rs.getString("target_url"),
                rs.getString("signing_secret"),rs.getString("body"),rs.getInt("attempt_count")),id);
    }
    public void finishAttempt(UUID id,UUID token,String outcome,Integer code,String error) {
        sql.update("UPDATE webhook_attempt SET finished_at=now(),outcome=?,status_code=?,error=? WHERE delivery_id=? AND lease_token=? AND finished_at IS NULL",
                outcome,code,error,id,token);
    }
    public void finishDelivery(UUID id,Status status,Integer code,String error,int delaySeconds) {
        sql.update("""
                UPDATE webhook_delivery SET status=?,last_status_code=?,last_error=?,lease_token=NULL,lease_expires_at=NULL,
                    next_attempt_at=now()+make_interval(secs=>?),delivered_at=CASE WHEN ?='DELIVERED' THEN now() ELSE NULL END,
                    updated_at=now() WHERE id=?
                """,status.name(),code,error,delaySeconds,status.name(),id);
    }
    public void replay(UUID id) {
        sql.update("""
                UPDATE webhook_delivery SET status='QUEUED',cycle_attempts=0,next_attempt_at=now(),updated_at=now()
                WHERE id=?
                """,id);
    }
}
