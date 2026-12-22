package io.meridian.financial.integration;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.meridian.financial.merchant.Merchant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Component
@ConditionalOnProperty(name = "meridian.kafka.enabled", havingValue = "true")
public class DomainEventConsumer {
    private static final Logger log = LoggerFactory.getLogger(DomainEventConsumer.class);
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final JdbcTemplate sql;
    private final ObjectMapper json;
    private final MerchantClient merchants;

    public DomainEventConsumer(JdbcTemplate sql, ObjectMapper json, MerchantClient merchants) {
        this.sql = sql;
        this.json = json;
        this.merchants = merchants;
    }

    @Transactional
    @KafkaListener(topics = "${meridian.kafka.merchant-topic:meridian.merchant.events.v1}",
            groupId = "${spring.kafka.consumer.group-id:financial-core-v1}")
    public void onMerchantEvent(String payload) {
        try {
            Map<String, Object> envelope = json.readValue(payload, MAP_TYPE);
            UUID eventId = UUID.fromString(String.valueOf(envelope.get("eventId")));
            if (sql.update("INSERT INTO kafka_consumed_event(event_id, topic) VALUES (?, ?) ON CONFLICT DO NOTHING",
                    eventId, "meridian.merchant.events.v1") == 0) {
                return;
            }
            String merchantId = String.valueOf(envelope.get("merchantId"));
            merchants.invalidateCache(merchantId);
            @SuppressWarnings("unchecked")
            Map<String, Object> data = (Map<String, Object>) envelope.get("data");
            if (data != null && data.containsKey("legalName") && data.containsKey("country") && data.containsKey("status")) {
                merchants.upsertProjection(merchantId, String.valueOf(data.get("legalName")),
                        String.valueOf(data.get("country")), Merchant.Status.valueOf(String.valueOf(data.get("status"))));
            }
        } catch (Exception e) {
            log.warn("merchant_event_consume_failed error={}", e.getMessage());
            throw new IllegalStateException("Failed to consume merchant event", e);
        }
    }

    @Transactional
    @KafkaListener(topics = "${meridian.kafka.risk-topic:meridian.risk.events.v1}",
            groupId = "${spring.kafka.consumer.group-id:financial-core-v1}")
    public void onRiskEvent(String payload) {
        try {
            Map<String, Object> envelope = json.readValue(payload, MAP_TYPE);
            UUID eventId = UUID.fromString(String.valueOf(envelope.get("eventId")));
            if (sql.update("INSERT INTO kafka_consumed_event(event_id, topic) VALUES (?, ?) ON CONFLICT DO NOTHING",
                    eventId, "meridian.risk.events.v1") == 0) {
                return;
            }
            String merchantId = String.valueOf(envelope.get("merchantId"));
            String eventType = String.valueOf(envelope.get("eventType"));
            Instant occurredAt = Instant.parse(String.valueOf(envelope.get("occurredAt")));
            String dataJson = json.writeValueAsString(envelope.get("data"));
            sql.update("""
                    INSERT INTO notification_event(id, source, merchant_id, event_type, payload, occurred_at)
                    VALUES (?, 'RISK', ?, ?, CAST(? AS jsonb), ?) ON CONFLICT DO NOTHING
                    """, eventId, merchantId, eventType, dataJson, Timestamp.from(occurredAt));
            sql.update("""
                    INSERT INTO webhook_delivery(id, event_id, subscription_id, status)
                    SELECT gen_random_uuid(), ?, s.id, 'QUEUED' FROM webhook_subscription s
                    WHERE s.merchant_id=? AND s.active AND s.created_at<=?
                      AND (?=ANY(s.event_types) OR '*'=ANY(s.event_types))
                    ON CONFLICT(event_id, subscription_id) DO NOTHING
                    """, eventId, merchantId, Timestamp.from(occurredAt), eventType);
        } catch (Exception e) {
            log.warn("risk_event_consume_failed error={}", e.getMessage());
            throw new IllegalStateException("Failed to consume risk event", e);
        }
    }
}
