package io.meridian.risk.consumer;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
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
public class PaymentEventConsumer {
    private static final Logger log = LoggerFactory.getLogger(PaymentEventConsumer.class);
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
    private final JdbcTemplate sql;
    private final ObjectMapper json;

    public PaymentEventConsumer(JdbcTemplate sql, ObjectMapper json) {
        this.sql = sql;
        this.json = json;
    }

    @Transactional
    @KafkaListener(topics = "${meridian.kafka.payment-topic:meridian.payment.events.v1}",
            groupId = "${spring.kafka.consumer.group-id:risk-engine-v1}")
    public void onPaymentEvent(String payload) {
        try {
            Map<String, Object> envelope = json.readValue(payload, MAP_TYPE);
            UUID eventId = UUID.fromString(String.valueOf(envelope.get("eventId")));
            int inserted = sql.update(
                    "INSERT INTO kafka_consumed_event(event_id, topic) VALUES (?, ?) ON CONFLICT DO NOTHING",
                    eventId, "meridian.payment.events.v1");
            if (inserted == 0) return;
            String eventType = String.valueOf(envelope.get("eventType"));
            if (!eventType.equals("payment.authorized") && !eventType.equals("payment.captured")
                    && !eventType.equals("payment.authorize_declined")) {
                return;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> data = (Map<String, Object>) envelope.get("data");
            if (data == null) return;
            UUID paymentId = UUID.fromString(String.valueOf(data.get("paymentId")));
            String merchantId = String.valueOf(envelope.get("merchantId"));
            String currency = String.valueOf(data.get("currency"));
            long amountMinor = ((Number) data.get("amountMinor")).longValue();
            Instant occurredAt = Instant.parse(String.valueOf(envelope.get("occurredAt")));
            sql.update("""
                    INSERT INTO risk_velocity_event(event_id, payment_id, merchant_id, currency, amount_minor, event_type, occurred_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING
                    """, eventId, paymentId, merchantId, currency, amountMinor, eventType, Timestamp.from(occurredAt));
        } catch (Exception e) {
            log.warn("payment_event_consume_failed error={}", e.getMessage());
            throw new IllegalStateException("Failed to consume payment event", e);
        }
    }
}
