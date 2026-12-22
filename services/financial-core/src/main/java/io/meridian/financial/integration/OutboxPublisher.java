package io.meridian.financial.integration;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.meridian.financial.operations.TraceContext;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Component
public class OutboxPublisher {
    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private record OutboxRow(UUID id, String table, String topic, String retryTopic, String dltTopic,
                             String aggregateType, String aggregateId, UUID commandId, String merchantId,
                             String eventType, String payloadJson, Instant occurredAt, int attemptCount) {}

    private final JdbcTemplate sql;
    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper json;
    private final boolean enabled;
    private final String paymentTopic;
    private final String paymentRetryTopic;
    private final String paymentDltTopic;
    private final String settlementTopic;
    private final String settlementRetryTopic;
    private final String settlementDltTopic;
    private final int maxAttempts;
    private final int retrySeconds;
    private final int batchSize;

    public OutboxPublisher(JdbcTemplate sql, KafkaTemplate<String, String> kafka, ObjectMapper json,
                           @Value("${meridian.kafka.enabled:false}") boolean enabled,
                           @Value("${meridian.kafka.payment-topic:meridian.payment.events.v1}") String paymentTopic,
                           @Value("${meridian.kafka.payment-retry-topic:meridian.payment.events.v1.retry}") String paymentRetryTopic,
                           @Value("${meridian.kafka.payment-dlt-topic:meridian.payment.events.v1.dlt}") String paymentDltTopic,
                           @Value("${meridian.kafka.settlement-topic:meridian.settlement.events.v1}") String settlementTopic,
                           @Value("${meridian.kafka.settlement-retry-topic:meridian.settlement.events.v1.retry}") String settlementRetryTopic,
                           @Value("${meridian.kafka.settlement-dlt-topic:meridian.settlement.events.v1.dlt}") String settlementDltTopic,
                           @Value("${meridian.kafka.outbox-max-attempts:5}") int maxAttempts,
                           @Value("${meridian.kafka.outbox-retry-seconds:2}") int retrySeconds,
                           @Value("${meridian.kafka.outbox-batch-size:50}") int batchSize) {
        this.sql = sql;
        this.kafka = kafka;
        this.json = json;
        this.enabled = enabled;
        this.paymentTopic = paymentTopic;
        this.paymentRetryTopic = paymentRetryTopic;
        this.paymentDltTopic = paymentDltTopic;
        this.settlementTopic = settlementTopic;
        this.settlementRetryTopic = settlementRetryTopic;
        this.settlementDltTopic = settlementDltTopic;
        this.maxAttempts = maxAttempts;
        this.retrySeconds = retrySeconds;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${meridian.kafka.outbox-poll-ms:500}")
    public void publishPending() {
        if (!enabled) return;
        for (OutboxRow row : claimPayments()) publishOne(row);
        for (OutboxRow row : claimMovements()) publishOne(row);
        for (OutboxRow row : claimDisputes()) publishOne(row);
    }

    private List<OutboxRow> claimPayments() {
        return sql.query("""
                WITH due AS (
                    SELECT id, payment_id FROM financial_event
                    WHERE kafka_published_at IS NULL AND kafka_dead_at IS NULL AND kafka_next_attempt_at <= now()
                    ORDER BY kafka_next_attempt_at, created_at
                    LIMIT ? FOR UPDATE SKIP LOCKED
                )
                UPDATE financial_event e
                SET kafka_attempts = e.kafka_attempts + 1,
                    kafka_next_attempt_at = now() + make_interval(secs => ? * LEAST(16, power(2, LEAST(e.kafka_attempts, 4))))
                FROM due JOIN payment p ON p.id = due.payment_id
                WHERE e.id = due.id
                RETURNING e.id, e.payment_id, e.command_id, p.merchant_id, e.event_type, e.payload::text, e.created_at, e.kafka_attempts
                """, (rs, n) -> new OutboxRow(
                rs.getObject("id", UUID.class), "financial_event", paymentTopic, paymentRetryTopic, paymentDltTopic,
                "PAYMENT", rs.getObject("payment_id", UUID.class).toString(), rs.getObject("command_id", UUID.class),
                rs.getString("merchant_id"), rs.getString("event_type"), rs.getString("payload"),
                rs.getTimestamp("created_at").toInstant(), rs.getInt("kafka_attempts")), batchSize, retrySeconds);
    }

    private List<OutboxRow> claimMovements() {
        return sql.query("""
                WITH due AS (
                    SELECT id, movement_id FROM movement_event
                    WHERE kafka_published_at IS NULL AND kafka_dead_at IS NULL AND kafka_next_attempt_at <= now()
                    ORDER BY kafka_next_attempt_at, created_at
                    LIMIT ? FOR UPDATE SKIP LOCKED
                )
                UPDATE movement_event e
                SET kafka_attempts = e.kafka_attempts + 1,
                    kafka_next_attempt_at = now() + make_interval(secs => ? * LEAST(16, power(2, LEAST(e.kafka_attempts, 4))))
                FROM due JOIN money_movement m ON m.id = due.movement_id
                WHERE e.id = due.id
                RETURNING e.id, e.movement_id, m.merchant_id, e.event_type, e.payload::text, e.created_at, e.kafka_attempts
                """, (rs, n) -> new OutboxRow(
                rs.getObject("id", UUID.class), "movement_event", settlementTopic, settlementRetryTopic, settlementDltTopic,
                "MOVEMENT", rs.getObject("movement_id", UUID.class).toString(), null,
                rs.getString("merchant_id"), rs.getString("event_type"), rs.getString("payload"),
                rs.getTimestamp("created_at").toInstant(), rs.getInt("kafka_attempts")), batchSize, retrySeconds);
    }

    private List<OutboxRow> claimDisputes() {
        return sql.query("""
                WITH due AS (
                    SELECT id, dispute_id FROM dispute_event
                    WHERE kafka_published_at IS NULL AND kafka_dead_at IS NULL AND kafka_next_attempt_at <= now()
                    ORDER BY kafka_next_attempt_at, created_at
                    LIMIT ? FOR UPDATE SKIP LOCKED
                )
                UPDATE dispute_event e
                SET kafka_attempts = e.kafka_attempts + 1,
                    kafka_next_attempt_at = now() + make_interval(secs => ? * LEAST(16, power(2, LEAST(e.kafka_attempts, 4))))
                FROM due JOIN dispute_case d ON d.id = due.dispute_id
                WHERE e.id = due.id
                RETURNING e.id, e.dispute_id, d.merchant_id, e.event_type,
                    jsonb_build_object('disputeId', d.id, 'paymentId', d.payment_id, 'currency', d.currency,
                        'amountMinor', d.amount_minor, 'status', d.status, 'reason', e.reason)::text AS payload,
                    e.created_at, e.kafka_attempts
                """, (rs, n) -> new OutboxRow(
                rs.getObject("id", UUID.class), "dispute_event", settlementTopic, settlementRetryTopic, settlementDltTopic,
                "DISPUTE", rs.getObject("dispute_id", UUID.class).toString(), null,
                rs.getString("merchant_id"), rs.getString("event_type"), rs.getString("payload"),
                rs.getTimestamp("created_at").toInstant(), rs.getInt("kafka_attempts")), batchSize, retrySeconds);
    }

    private void publishOne(OutboxRow row) {
        String envelope;
        try {
            Map<String, Object> rawData = json.readValue(row.payloadJson(), MAP_TYPE);
            if ("PAYMENT".equals(row.aggregateType()) && !rawData.containsKey("paymentId") && rawData.containsKey("id")) {
                rawData.put("paymentId", rawData.get("id"));
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("eventId", row.id().toString());
            body.put("eventType", row.eventType());
            body.put("schemaVersion", 1);
            body.put("sourceService", "financial-core");
            body.put("merchantId", row.merchantId());
            body.put("aggregateType", row.aggregateType());
            body.put("aggregateId", row.aggregateId());
            if (row.commandId() != null) body.put("commandId", row.commandId().toString());
            body.put("occurredAt", row.occurredAt().toString());
            body.put("correlationId", row.id().toString());
            body.put("data", rawData);
            envelope = json.writeValueAsString(body);
        } catch (Exception e) {
            markDead(row, "serialization_error: " + e.getMessage());
            sendBestEffort(row.dltTopic(), row, row.payloadJson(), e.getMessage());
            return;
        }
        String destination = row.attemptCount() > 1 ? row.retryTopic() : row.topic();
        try {
            ProducerRecord<String, String> record = new ProducerRecord<>(destination, row.merchantId(), envelope);
            addHeaders(record, row);
            kafka.send(record).get(5, TimeUnit.SECONDS);
            if (!destination.equals(row.topic())) {
                ProducerRecord<String, String> primary = new ProducerRecord<>(row.topic(), row.merchantId(), envelope);
                addHeaders(primary, row);
                kafka.send(primary).get(5, TimeUnit.SECONDS);
            }
            sql.update("UPDATE " + row.table() + " SET kafka_published_at=now(), kafka_last_error=NULL WHERE id=?", row.id());
        } catch (Exception e) {
            log.warn("core_outbox_publish_failed table={} event_id={} attempt={} error={}",
                    row.table(), row.id(), row.attemptCount(), e.getMessage());
            if (row.attemptCount() >= maxAttempts) {
                markDead(row, e.getMessage());
                sendBestEffort(row.dltTopic(), row, envelope, e.getMessage());
            } else {
                sql.update("UPDATE " + row.table() + " SET kafka_last_error=? WHERE id=?", truncate(e.getMessage()), row.id());
            }
        }
    }

    private void markDead(OutboxRow row, String error) {
        sql.update("UPDATE " + row.table() + " SET kafka_dead_at=now(), kafka_last_error=? WHERE id=?",
                truncate(error), row.id());
    }

    private void sendBestEffort(String topic, OutboxRow row, String payload, String error) {
        try {
            ProducerRecord<String, String> record = new ProducerRecord<>(topic, row.merchantId(), payload);
            addHeaders(record, row);
            record.headers().add(new RecordHeader("x-dlt-reason",
                    (error == null ? "unknown" : error).getBytes(StandardCharsets.UTF_8)));
            kafka.send(record).get(5, TimeUnit.SECONDS);
        } catch (Exception secondary) {
            log.error("core_outbox_dlt_failed event_id={} error={}", row.id(), secondary.getMessage());
        }
    }

    private static void addHeaders(ProducerRecord<String, String> record, OutboxRow row) {
        record.headers().add(new RecordHeader("x-event-type", row.eventType().getBytes(StandardCharsets.UTF_8)));
        record.headers().add(new RecordHeader("x-source-service", "financial-core".getBytes(StandardCharsets.UTF_8)));
        record.headers().add(new RecordHeader("x-attempt", String.valueOf(row.attemptCount()).getBytes(StandardCharsets.UTF_8)));
        record.headers().add(new RecordHeader("traceparent", TraceContext.currentTraceparent().getBytes(StandardCharsets.UTF_8)));
    }

    private static String truncate(String value) {
        if (value == null) return "unknown_error";
        return value.length() > 500 ? value.substring(0, 500) : value;
    }
}
