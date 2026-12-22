package io.meridian.financial.integration;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.meridian.financial.domain.DomainException;
import io.meridian.financial.merchant.Merchant;
import io.meridian.financial.operations.TraceContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Component
@DependsOn("schemaMigrator")
public class MerchantClient {
    private record IntrospectRequest(String merchantId, String token) {}
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record IntrospectResult(boolean active, String merchantId, String legalName, String country,
                                   Merchant.Status merchantStatus, String riskTier, Merchant.Role role,
                                   List<String> scopes, String principalType, int cacheTtlSeconds) {}
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record RemoteMerchant(String merchantId, String legalName, String country, Merchant.Status status,
                                  Instant createdAt, Instant updatedAt) {}
    private record OpsAuthRequest(String authorization, String opsSecret, List<String> requiredRoles) {}
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record OpsAuthResponse(boolean allowed, String actorId, String email, String role, boolean legacySecret) {}

    private final HttpClient http;
    private final ObjectMapper json;
    private final JdbcTemplate sql;
    private final SharedAuthCache authCache;
    private final String baseUrl;
    private final String internalSecret;
    private final byte[] opsSecret;
    private final boolean allowLegacyOpsSecret;
    private final long authCacheMs;

    public MerchantClient(ObjectMapper json, JdbcTemplate sql, SharedAuthCache authCache,
                          @Value("${meridian.merchant-management-url:http://127.0.0.1:8085}") String baseUrl,
                          @Value("${meridian.internal-secret:local-internal-secret}") String internalSecret,
                          @Value("${meridian.ops-secret:local-ops-secret}") String opsSecret,
                          @Value("${meridian.allow-legacy-ops-secret:true}") boolean allowLegacyOpsSecret,
                          @Value("${meridian.merchant-auth-cache-ms:5000}") long authCacheMs) {
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        this.json = json;
        this.sql = sql;
        this.authCache = authCache;
        this.baseUrl = baseUrl.replaceAll("/+$", "");
        this.internalSecret = internalSecret;
        this.opsSecret = opsSecret.getBytes(StandardCharsets.UTF_8);
        this.allowLegacyOpsSecret = allowLegacyOpsSecret;
        this.authCacheMs = Math.max(0, authCacheMs);
    }

    public IntrospectResult introspect(String merchantId, String token) {
        String tokenHash = sha256(token);
        // Read auth_ver before calling merchant-management so a mid-flight INCR cannot serve a stale write.
        Optional<String> version = authCacheMs > 0 ? authCache.currentVersion(merchantId) : Optional.empty();
        if (version.isPresent()) {
            Optional<String> hit = authCache.get(merchantId, version.get(), tokenHash);
            if (hit.isPresent()) {
                try {
                    return json.readValue(hit.get(), IntrospectResult.class);
                } catch (Exception ignored) {
                    // Corrupt entry falls through to authoritative introspection.
                }
            }
        }
        try {
            String payload = json.writeValueAsString(new IntrospectRequest(merchantId, token));
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/internal/v1/auth/introspect"))
                    .timeout(Duration.ofSeconds(3))
                    .header("Content-Type", "application/json")
                    .header("X-Internal-Secret", internalSecret)
                    .header("traceparent", TraceContext.currentTraceparent())
                    .POST(HttpRequest.BodyPublishers.ofString(payload))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 401) {
                throw new DomainException("unauthorized", "Valid merchant credential required", 401);
            }
            if (response.statusCode() == 403) {
                throw new DomainException("merchant_inactive", "Merchant is not active", 403);
            }
            if (response.statusCode() == 404) {
                throw new DomainException("merchant_not_found", "Merchant not found", 404);
            }
            if (response.statusCode() != 200) {
                throw new DomainException("merchant_service_unavailable", "Merchant management service unavailable", 503);
            }
            IntrospectResult result = json.readValue(response.body(), IntrospectResult.class);
            upsertProjection(result.merchantId(), result.legalName(), result.country(), result.merchantStatus());
            if (version.isPresent()) {
                long ttlMs = Math.min(authCacheMs, result.cacheTtlSeconds() * 1000L);
                authCache.put(merchantId, version.get(), tokenHash, response.body(), ttlMs);
            }
            return result;
        } catch (DomainException e) {
            throw e;
        } catch (Exception e) {
            throw new DomainException("merchant_service_unavailable", "Unable to validate merchant credentials", 503);
        }
    }

    public Optional<Merchant> find(String merchantId) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/internal/v1/merchants/" + merchantId))
                    .timeout(Duration.ofSeconds(3))
                    .header("X-Internal-Secret", internalSecret)
                    .header("traceparent", TraceContext.currentTraceparent())
                    .GET()
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 404) return Optional.empty();
            if (response.statusCode() != 200) {
                throw new DomainException("merchant_service_unavailable", "Merchant management service unavailable", 503);
            }
            RemoteMerchant remote = json.readValue(response.body(), RemoteMerchant.class);
            upsertProjection(remote.merchantId(), remote.legalName(), remote.country(), remote.status());
            return Optional.of(new Merchant(remote.merchantId(), remote.legalName(), remote.country(),
                    remote.status(), remote.createdAt(), remote.updatedAt()));
        } catch (DomainException e) {
            throw e;
        } catch (Exception e) {
            throw new DomainException("merchant_service_unavailable", "Unable to query merchant profile", 503);
        }
    }

    public void upsertProjection(String merchantId, String legalName, String country, Merchant.Status status) {
        if (merchantId == null || legalName == null || country == null || status == null) return;
        sql.update("""
                INSERT INTO merchant_profile(merchant_id, legal_name, country, status, updated_at)
                VALUES (?, ?, ?, ?, now())
                ON CONFLICT(merchant_id) DO UPDATE SET
                    legal_name=EXCLUDED.legal_name,
                    country=EXCLUDED.country,
                    status=EXCLUDED.status,
                    updated_at=now()
                """, merchantId, legalName, country, status.name());
    }

    public void invalidateCache(String merchantId) {
        authCache.invalidate(merchantId);
    }

    public void requireOps(String authorization, String legacyOpsHeader) {
        if ((authorization == null || authorization.isBlank()) && allowLegacyOpsSecret && legacyOpsHeader != null) {
            if (MessageDigest.isEqual(opsSecret, legacyOpsHeader.getBytes(StandardCharsets.UTF_8))) return;
            throw new DomainException("unauthorized", "Operations credentials required", 401);
        }
        if ((authorization == null || authorization.isBlank()) && (legacyOpsHeader == null || legacyOpsHeader.isBlank())) {
            throw new DomainException("unauthorized", "Operations credentials required", 401);
        }
        try {
            String body = json.writeValueAsString(new OpsAuthRequest(authorization, legacyOpsHeader, List.of()));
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
                throw new DomainException("merchant_service_unavailable", "Merchant auth service unavailable", 503);
            }
            OpsAuthResponse parsed = json.readValue(response.body(), OpsAuthResponse.class);
            if (!parsed.allowed()) {
                throw new DomainException("forbidden", "Operator role cannot perform this action", 403);
            }
        } catch (DomainException e) {
            throw e;
        } catch (Exception e) {
            throw new DomainException("merchant_service_unavailable", "Unable to verify operator credentials", 503);
        }
    }

    private static String sha256(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
