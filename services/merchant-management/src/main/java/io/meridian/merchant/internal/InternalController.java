package io.meridian.merchant.internal;

import io.meridian.merchant.domain.DomainException;
import io.meridian.merchant.identity.IdentityService;
import io.meridian.merchant.identity.Member;
import io.meridian.merchant.merchant.Merchant;
import io.meridian.merchant.merchant.MerchantService;
import io.meridian.merchant.merchant.MerchantStore;
import io.meridian.merchant.operator.Operator;
import io.meridian.merchant.operator.OperatorPrincipal;
import io.meridian.merchant.operator.OperatorService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/internal/v1")
public class InternalController {
    public record IntrospectRequest(String merchantId, String token) {}
    public record IntrospectResponse(boolean active, String merchantId, String legalName, String country,
                                     Merchant.Status merchantStatus, Merchant.RiskTier riskTier,
                                     Merchant.Role role, List<String> scopes, String principalType,
                                     UUID memberId, int cacheTtlSeconds) {}
    public record OpsAuthorizeRequest(String authorization, String opsSecret, List<Operator.Role> requiredRoles) {}
    public record OpsAuthorizeResponse(boolean allowed, String actorId, String email, Operator.Role role, boolean legacySecret) {}

    private final MerchantService merchants;
    private final IdentityService identity;
    private final OperatorService operators;
    private final byte[] internalSecret;

    public InternalController(MerchantService merchants, IdentityService identity, OperatorService operators,
                              @Value("${meridian.internal-secret:local-internal-secret}") String internalSecret) {
        this.merchants = merchants;
        this.identity = identity;
        this.operators = operators;
        this.internalSecret = internalSecret.getBytes(StandardCharsets.UTF_8);
    }

    @PostMapping("/auth/introspect")
    public IntrospectResponse introspect(@RequestHeader(value = "X-Internal-Secret", required = false) String secret,
                                         @RequestBody IntrospectRequest request) {
        requireInternal(secret);
        if (request == null || request.merchantId() == null || request.token() == null) {
            throw new DomainException("invalid_request", "merchantId and token required", 400);
        }
        Merchant merchant = merchants.find(request.merchantId())
                .orElseThrow(() -> new DomainException("unauthorized", "Valid merchant credential required", 401));
        if (request.token().startsWith("mds_")) {
            Member member = identity.authenticateMember(request.merchantId(), request.token());
            return new IntrospectResponse(true, merchant.merchantId(), merchant.legalName(), merchant.country(),
                    merchant.status(), merchant.riskTier(), member.role(), Merchant.defaultScopes(member.role()),
                    "MEMBER_SESSION", member.id(), 5);
        }
        MerchantStore.ApiKey key = merchants.authenticateKey(request.merchantId(), request.token());
        return new IntrospectResponse(true, merchant.merchantId(), merchant.legalName(), merchant.country(),
                merchant.status(), merchant.riskTier(), key.role(), key.scopes(),
                "API_KEY", null, 5);
    }

    @GetMapping("/merchants/{merchantId}")
    public ResponseEntity<Merchant> merchant(@RequestHeader(value = "X-Internal-Secret", required = false) String secret,
                                             @PathVariable String merchantId) {
        requireInternal(secret);
        return merchants.find(merchantId).map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
    }

    @PostMapping("/ops/authorize")
    public OpsAuthorizeResponse authorizeOps(@RequestHeader(value = "X-Internal-Secret", required = false) String secret,
                                             @RequestBody OpsAuthorizeRequest request) {
        requireInternal(secret);
        OperatorPrincipal principal = operators.authenticate(request.authorization(), request.opsSecret());
        boolean allowed = request.requiredRoles() == null || request.requiredRoles().isEmpty()
                || request.requiredRoles().contains(principal.role());
        return new OpsAuthorizeResponse(allowed, principal.actorId(), principal.email(), principal.role(), principal.legacySecret());
    }

    private void requireInternal(String supplied) {
        if (supplied == null || !MessageDigest.isEqual(internalSecret, supplied.getBytes(StandardCharsets.UTF_8))) {
            throw new DomainException("unauthorized", "Internal service credentials required", 401);
        }
    }
}
