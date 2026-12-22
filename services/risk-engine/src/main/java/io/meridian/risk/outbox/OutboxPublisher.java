package io.meridian.risk.outbox;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.meridian.risk.operations.TraceContext;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@Component
public class OutboxPublisher {
    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final OutboxStore store;
    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper json;
    private final boolean enabled;
    private final String topic;
    private final String retryTopic;
    private final String dltTopic;
    private final int maxAttempts;
    private final int retrySeconds;
    private final int batchSize;

    public OutboxPublisher(OutboxStore store, KafkaTemplate<String, String> kafka, ObjectMapper json,
                           @Value("${meridian.kafka.enabled:false}") boolean enabled,
                           @Value("${meridian.kafka.topic:meridian.risk.events.v1}") String topic,
                           @Value("${meridian.kafka.retry-topic:meridian.risk.events.v1.retry}") String retryTopic,
                           @Value("${meridian.kafka.dlt-topic:meridian.risk.events.v1.dlt}") String dltTopic,
                           @Value("${meridian.kafka.outbox-max-attempts:5}") int maxAttempts,
                           @Value("${meridian.kafka.outbox-retry-seconds:2}") int retrySeconds,
                           @Value("${meridian.kafka.outbox-batch-size:50}") int batchSize) {
        this.store = store;
        this.kafka = kafka;
        this.json = json;
        this.enabled = enabled;
        this.topic = topic;
        this.retryTopic = retryTopic;
        this.dltTopic = dltTopic;
        this.maxAttempts = maxAttempts;
        this.retrySeconds = retrySeconds;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${meridian.kafka.outbox-poll-ms:500}")
    public void publishPending() {
        if (!enabled) return;
        List<OutboxStore.Event> batch = store.claimDue(batchSize, retrySeconds);
        for (OutboxStore.Event event : batch) publishOne(event);
    }

    void publishOne(OutboxStore.Event event) {
        String envelope;
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("eventId", event.id().toString());
            body.put("eventType", event.eventType());
            body.put("schemaVersion", 1);
            body.put("sourceService", "risk-engine");
            body.put("merchantId", event.merchantId());
            body.put("aggregateType", event.aggregateType());
            body.put("aggregateId", event.aggregateId());
            body.put("occurredAt", event.occurredAt().toString());
            body.put("correlationId", event.correlationId());
            if (event.actorId() != null) body.put("actorId", event.actorId());
            body.put("data", json.readValue(event.payloadJson(), MAP_TYPE));
            envelope = json.writeValueAsString(body);
        } catch (Exception e) {
            store.markDead(event.id(), "serialization_error: " + e.getMessage());
            sendBestEffort(dltTopic, event.merchantId(), event.payloadJson(), event, e.getMessage());
            return;
        }
        String destination = event.attemptCount() > 1 ? retryTopic : topic;
        try {
            ProducerRecord<String, String> record = new ProducerRecord<>(destination, event.merchantId(), envelope);
            addHeaders(record, event);
            kafka.send(record).get(5, TimeUnit.SECONDS);
            if (!destination.equals(topic)) {
                ProducerRecord<String, String> primary = new ProducerRecord<>(topic, event.merchantId(), envelope);
                addHeaders(primary, event);
                kafka.send(primary).get(5, TimeUnit.SECONDS);
            }
            store.markPublished(event.id());
        } catch (Exception e) {
            log.warn("risk_outbox_publish_failed event_id={} attempt={} error={}", event.id(), event.attemptCount(), e.getMessage());
            if (event.attemptCount() >= maxAttempts) {
                store.markDead(event.id(), e.getMessage());
                sendBestEffort(dltTopic, event.merchantId(), envelope, event, e.getMessage());
            } else {
                store.markRetry(event.id(), e.getMessage());
            }
        }
    }

    private void sendBestEffort(String target, String key, String value, OutboxStore.Event event, String error) {
        try {
            ProducerRecord<String, String> record = new ProducerRecord<>(target, key, value);
            addHeaders(record, event);
            record.headers().add(new RecordHeader("x-dlt-reason",
                    (error == null ? "unknown" : error).getBytes(StandardCharsets.UTF_8)));
            kafka.send(record).get(5, TimeUnit.SECONDS);
        } catch (Exception secondary) {
            log.error("risk_outbox_dlt_publish_failed event_id={} error={}", event.id(), secondary.getMessage());
        }
    }

    private static void addHeaders(ProducerRecord<String, String> record, OutboxStore.Event event) {
        record.headers().add(new RecordHeader("x-event-type", event.eventType().getBytes(StandardCharsets.UTF_8)));
        record.headers().add(new RecordHeader("x-correlation-id", event.correlationId().getBytes(StandardCharsets.UTF_8)));
        record.headers().add(new RecordHeader("traceparent", TraceContext.currentTraceparent().getBytes(StandardCharsets.UTF_8)));
        record.headers().add(new RecordHeader("x-source-service", "risk-engine".getBytes(StandardCharsets.UTF_8)));
        record.headers().add(new RecordHeader("x-attempt", String.valueOf(event.attemptCount()).getBytes(StandardCharsets.UTF_8)));
    }
}
