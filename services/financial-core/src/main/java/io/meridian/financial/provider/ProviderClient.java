package io.meridian.financial.provider;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.meridian.financial.domain.DomainException;
import io.meridian.financial.domain.Payment;
import io.meridian.financial.domain.PaymentCommand;
import io.meridian.financial.movement.Movement;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;

@Component
public class ProviderClient {
    public record Request(UUID commandId, UUID paymentId, Payment.Operation operation,
                          long amountMinor, String currency, String scenario) {}
    public record Result(UUID commandId, UUID paymentId, Payment.Operation operation,
                         long amountMinor, String currency, Payment.Outcome outcome) {}

    public record TransferRequest(UUID movementId, UUID paymentId, String beneficiaryReference,
                                  Movement.Type type, long amountMinor, String currency, String scenario) {}
    public record TransferResult(UUID movementId, UUID paymentId, Movement.Type type,
                                 long amountMinor, String currency, Payment.Outcome outcome) {}

    private final String baseUrl;
    private final String secret;
    private final Duration timeout;
    private final ObjectMapper json;
    private final HttpClient client;

    public ProviderClient(@Value("${meridian.provider-url}") String baseUrl,
                          @Value("${meridian.provider-secret}") String secret,
                          @Value("${meridian.provider-timeout-ms}") long timeoutMillis,
                          ObjectMapper json) {
        this.baseUrl = baseUrl.replaceAll("/+$", "");
        this.secret = secret;
        this.timeout = Duration.ofMillis(timeoutMillis);
        this.json = json;
        this.client = HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    public Result execute(PaymentCommand command, Payment payment) {
        Request body = new Request(command.id(), payment.id(), command.operation(), command.amountMinor(),
                payment.currency(), payment.scenario());
        return post("/internal/v1/operations", body, Result.class);
    }

    public TransferResult transfer(Movement movement, String beneficiaryReference) {
        return post("/internal/v1/transfers", new TransferRequest(movement.id(), movement.paymentId(), beneficiaryReference,
                movement.type(), movement.amountMinor(), movement.currency(), movement.scenario()), TransferResult.class);
    }

    private <T> T post(String path, Object body, Class<T> type) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                    .timeout(timeout)
                    .header("Content-Type", "application/json")
                    .header("X-Provider-Secret", secret)
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) throw unavailable();
            return json.readValue(response.body(), type);
        } catch (IOException e) {
            throw unavailable();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable();
        }
    }

    private DomainException unavailable() {
        return new DomainException("provider_unavailable", "Provider outcome is unknown; retry using the same idempotency key", 503);
    }
}
