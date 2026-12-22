package io.meridian.financial.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.meridian.financial.domain.Payment;
import io.meridian.financial.operations.TraceContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Component
public class SettlementClient {
    private static final Logger log = LoggerFactory.getLogger(SettlementClient.class);
    private record SyncCaptureRequest(UUID paymentId, String merchantId, String currency, long capturedMinor, Instant capturedAt) {}

    private final HttpClient http;
    private final ObjectMapper json;
    private final URI syncUri;
    private final String internalSecret;
    private final boolean enabled;

    public SettlementClient(ObjectMapper json,
                            @Value("${meridian.settlement-operations-url:http://127.0.0.1:8087}") String baseUrl,
                            @Value("${meridian.internal-secret:local-internal-secret}") String internalSecret,
                            @Value("${meridian.settlement-sync-enabled:true}") boolean enabled) {
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
        this.json = json;
        this.syncUri = URI.create(baseUrl.replaceAll("/+$", "") + "/internal/v1/settlements/sync-capture");
        this.internalSecret = internalSecret;
        this.enabled = enabled;
    }

    // Best-effort post-commit notification; Kafka remains the durable async backbone when enabled.
    public void syncCapture(Payment payment) {
        if (!enabled || payment == null || payment.capturedMinor() <= 0) return;
        try {
            String body = json.writeValueAsString(new SyncCaptureRequest(
                    payment.id(), payment.merchantId(), payment.currency(), payment.capturedMinor(), Instant.now()));
            HttpRequest request = HttpRequest.newBuilder(syncUri)
                    .timeout(Duration.ofMillis(1500))
                    .header("Content-Type", "application/json")
                    .header("X-Internal-Secret", internalSecret)
                    .header("traceparent", TraceContext.currentTraceparent())
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<Void> response = http.send(request, HttpResponse.BodyHandlers.discarding());
            if (response.statusCode() >= 400) {
                log.warn("settlement_sync_capture_rejected payment_id={} status={}", payment.id(), response.statusCode());
            }
        } catch (Exception e) {
            log.warn("settlement_sync_capture_failed payment_id={} error={}", payment.id(), e.getMessage());
        }
    }
}
