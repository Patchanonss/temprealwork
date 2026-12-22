package io.meridian.settlement.auth;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.meridian.settlement.domain.DomainException;
import io.meridian.settlement.operations.TraceContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.List;

@Component
public class MerchantAuthClient {
    private record AuthRequest(String authorization, String opsSecret, List<String> requiredRoles) {}
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record AuthResponse(boolean allowed, String actorId, String email, String role, boolean legacySecret) {}
    private record IntrospectRequest(String merchantId, String token) {}
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record IntrospectResponse(boolean active, String merchantId, String merchantStatus, String role) {}

    private final HttpClient http;
    private final ObjectMapper json;
    private final String baseUrl;
    private final String internalSecret;
    private final byte[] opsSecret;
    private final boolean allowLegacyOpsSecret;

    public MerchantAuthClient(ObjectMapper json,
                              @Value("${meridian.merchant-management-url:http://127.0.0.1:8085}") String baseUrl,
                              @Value("${meridian.internal-secret:local-internal-secret}") String internalSecret,
                              @Value("${meridian.ops-secret:local-ops-secret}") String opsSecret,
                              @Value("${meridian.allow-legacy-ops-secret:true}") boolean allowLegacyOpsSecret) {
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        this.json = json;
        this.baseUrl = baseUrl.replaceAll("/+$", "");
        this.internalSecret = internalSecret;
        this.opsSecret = opsSecret.getBytes(StandardCharsets.UTF_8);
        this.allowLegacyOpsSecret = allowLegacyOpsSecret;
    }

    public OperatorPrincipal authorizeOps(String authorization, String legacyOpsHeader, String[] requiredRoles) {
        if ((authorization == null || authorization.isBlank()) && allowLegacyOpsSecret && legacyOpsHeader != null) {
            if (MessageDigest.isEqual(opsSecret, legacyOpsHeader.getBytes(StandardCharsets.UTF_8))) {
                return new OperatorPrincipal("legacy-ops", "legacy-ops@meridian.local", "OPS_ADMIN", true);
            }
            throw new DomainException("unauthorized", "Operations credentials required", 401);
        }
        if ((authorization == null || authorization.isBlank()) && (legacyOpsHeader == null || legacyOpsHeader.isBlank())) {
            throw new DomainException("unauthorized", "Operations credentials required", 401);
        }
        try {
            String body = json.writeValueAsString(new AuthRequest(authorization, legacyOpsHeader,
                    requiredRoles == null ? List.of() : List.of(requiredRoles)));
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/internal/v1/ops/authorize"))
                    .timeout(Duration.ofSeconds(3))
                    .header("Content-Type", "application/json")
                    .header("X-Internal-Secret", internalSecret)
                    .header("traceparent", TraceContext.currentTraceparent())
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 401) {
                throw new DomainException("unauthorized", "Operations credentials required", 401);
            }
            if (response.statusCode() != 200) {
                throw new DomainException("auth_service_unavailable", "Merchant auth service unavailable", 503);
            }
            AuthResponse parsed = json.readValue(response.body(), AuthResponse.class);
            if (!parsed.allowed()) {
                throw new DomainException("forbidden", "Operator role cannot perform this settlement action", 403);
            }
            return new OperatorPrincipal(parsed.actorId(), parsed.email(), parsed.role(), parsed.legacySecret());
        } catch (DomainException e) {
            throw e;
        } catch (Exception e) {
            throw new DomainException("auth_service_unavailable", "Unable to verify operator credentials", 503);
        }
    }

    public IntrospectResponse authorizeMerchant(String merchantId, String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            throw new DomainException("unauthorized", "Merchant bearer token required", 401);
        }
        try {
            String body = json.writeValueAsString(new IntrospectRequest(merchantId, authorization.substring(7)));
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/internal/v1/auth/introspect"))
                    .timeout(Duration.ofSeconds(3))
                    .header("Content-Type", "application/json")
                    .header("X-Internal-Secret", internalSecret)
                    .header("traceparent", TraceContext.currentTraceparent())
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 401 || response.statusCode() == 404) {
                throw new DomainException("unauthorized", "Invalid merchant credential", 401);
            }
            if (response.statusCode() == 403) {
                throw new DomainException("merchant_inactive", "Merchant is not active", 403);
            }
            if (response.statusCode() != 200) {
                throw new DomainException("auth_service_unavailable", "Merchant auth service unavailable", 503);
            }
            return json.readValue(response.body(), IntrospectResponse.class);
        } catch (DomainException e) {
            throw e;
        } catch (Exception e) {
            throw new DomainException("auth_service_unavailable", "Unable to verify merchant credential", 503);
        }
    }
}
