package io.meridian.settlement.consumer;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.meridian.settlement.settlement.SettlementService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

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
    private final SettlementService settlements;

    public PaymentEventConsumer(JdbcTemplate sql, ObjectMapper json, SettlementService settlements) {
        this.sql = sql;
        this.json = json;
        this.settlements = settlements;
    }

    @Transactional
    @KafkaListener(topics = "${meridian.kafka.payment-topic:meridian.payment.events.v1}",
            groupId = "${spring.kafka.consumer.group-id:settlement-operations-v1}")
    public void onPaymentEvent(String payload) {
        try {
            Map<String, Object> envelope = json.readValue(payload, MAP_TYPE);
            UUID eventId = UUID.fromString(String.valueOf(envelope.get("eventId")));
            if (sql.update("INSERT INTO kafka_consumed_event(event_id, topic) VALUES (?, ?) ON CONFLICT DO NOTHING",
                    eventId, "meridian.payment.events.v1") == 0) {
                return;
            }
            String eventType = String.valueOf(envelope.get("eventType"));
            if (!"payment.captured".equals(eventType)) return;
            @SuppressWarnings("unchecked")
            Map<String, Object> data = (Map<String, Object>) envelope.get("data");
            if (data == null) return;
            UUID paymentId = UUID.fromString(String.valueOf(data.get("paymentId")));
            String merchantId = String.valueOf(envelope.get("merchantId"));
            String currency = String.valueOf(data.get("currency"));
            long capturedMinor = ((Number) data.get("capturedMinor")).longValue();
            if (capturedMinor <= 0) return;
            Instant occurredAt = Instant.parse(String.valueOf(envelope.get("occurredAt")));
            settlements.syncCapture(paymentId, merchantId, currency, capturedMinor, occurredAt);
        } catch (Exception e) {
            log.warn("settlement_payment_event_failed error={}", e.getMessage());
            throw new IllegalStateException("Failed to consume payment event", e);
        }
    }
}
