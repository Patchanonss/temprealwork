package io.meridian.financial.integration;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.meridian.financial.domain.DomainException;
import io.meridian.financial.domain.Payment;
import io.meridian.financial.operations.TraceContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;

@Component
public class RiskClient {
    public record EvaluateRequest(UUID paymentId, String merchantId, String currency, long amountMinor, String country) {}
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Decision(UUID id, UUID paymentId, String status, String reason) {
        public boolean permitted() {
            return "ALLOW".equals(status) || "APPROVED".equals(status);
        }

        public DomainException denied() {
            return "REVIEW".equals(status)
                    ? new DomainException("risk_review_required", "Payment requires manual risk review", 409)
                    : new DomainException("risk_blocked", "Payment was blocked by risk policy or review", 403);
        }
    }

    private final HttpClient http;
    private final ObjectMapper json;
    private final URI evaluateUri;
    private final String internalSecret;
    private final Duration timeout;

    public RiskClient(ObjectMapper json,
                      @Value("${meridian.risk-engine-url:http://127.0.0.1:8086}") String riskUrl,
                      @Value("${meridian.internal-secret:local-internal-secret}") String internalSecret,
                      @Value("${meridian.risk-timeout-ms:1500}") long timeoutMs) {
        this.timeout = Duration.ofMillis(Math.max(100, timeoutMs));
        this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
        this.json = json;
        this.evaluateUri = URI.create(riskUrl.replaceAll("/+$", "") + "/internal/v1/risk/evaluate");
        this.internalSecret = internalSecret;
    }

    // Fail-closed: if risk-engine times out or is unavailable, deny authorization with 503.
    public Decision evaluate(Payment payment, String country) {
        try {
            String payload = json.writeValueAsString(new EvaluateRequest(
                    payment.id(), payment.merchantId(), payment.currency(), payment.amountMinor(), country));
            HttpRequest request = HttpRequest.newBuilder(evaluateUri)
                    .timeout(timeout)
                    .header("Content-Type", "application/json")
                    .header("X-Internal-Secret", internalSecret)
                    .header("traceparent", TraceContext.currentTraceparent())
                    .POST(HttpRequest.BodyPublishers.ofString(payload))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new DomainException("risk_engine_unavailable", "Risk engine unavailable (fail-closed)", 503);
            }
            return json.readValue(response.body(), Decision.class);
        } catch (DomainException e) {
            throw e;
        } catch (Exception e) {
            throw new DomainException("risk_engine_unavailable", "Risk engine timed out or unreachable (fail-closed)", 503);
        }
    }
}
