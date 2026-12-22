package io.meridian.merchant.merchant;

import io.meridian.merchant.operator.Operator;
import io.meridian.merchant.operator.OperatorPrincipal;
import io.meridian.merchant.operator.OpsAccess;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

@RestController
@RequestMapping("/ops/v1/merchants")
public class MerchantController {
    public record CreateRequest(String merchantId, String legalName, String country,
                                Merchant.RiskTier riskTier, String taxId, Boolean kycEnforcementOverride) {}
    public record ReviewRequest(String reason) {}
    public record UpdateProfileRequest(Merchant.RiskTier riskTier, String taxId, Boolean kycEnforcementOverride, String reason) {}
    public record KeyRequest(String name, Merchant.Role role, List<String> scopes) {}
    public record RotateKeyRequest(Integer graceSeconds) {}

    private final MerchantService merchants;

    public MerchantController(MerchantService merchants) {
        this.merchants = merchants;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_SUPPORT})
    public Merchant create(@RequestBody CreateRequest request, HttpServletRequest http) {
        OperatorPrincipal actor = actor(http);
        return merchants.create(request.merchantId(), request.legalName(), request.country(),
                request.riskTier(), request.taxId(), request.kycEnforcementOverride(), actor);
    }

    @GetMapping
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_RISK, Operator.Role.OPS_FINANCE,
            Operator.Role.OPS_SUPPORT, Operator.Role.OPS_READ_ONLY})
    public List<Merchant> list(@RequestParam(required = false) Merchant.Status status,
                               @RequestParam(defaultValue = "100") int limit) {
        return merchants.list(status, limit);
    }

    @GetMapping("/{merchantId}")
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_RISK, Operator.Role.OPS_FINANCE,
            Operator.Role.OPS_SUPPORT, Operator.Role.OPS_READ_ONLY})
    public Merchant get(@PathVariable String merchantId) {
        return merchants.get(merchantId);
    }

    @PatchMapping("/{merchantId}")
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_RISK, Operator.Role.OPS_SUPPORT})
    public Merchant updateProfile(@PathVariable String merchantId, @RequestBody UpdateProfileRequest request,
                                  HttpServletRequest http) {
        return merchants.updateProfile(merchantId, request.riskTier(), request.taxId(),
                request.kycEnforcementOverride(), request.reason(), actor(http));
    }

    @PostMapping("/{merchantId}/{action:submit|approve|reject|suspend|resume}")
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_RISK, Operator.Role.OPS_SUPPORT})
    public Merchant transition(@PathVariable String merchantId, @PathVariable String action,
                               @RequestBody(required = false) ReviewRequest request, HttpServletRequest http) {
        return merchants.transition(merchantId, Merchant.Action.valueOf(action.toUpperCase(Locale.ROOT)),
                request == null ? null : request.reason(), actor(http));
    }

    @GetMapping("/{merchantId}/reviews")
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_RISK, Operator.Role.OPS_FINANCE,
            Operator.Role.OPS_SUPPORT, Operator.Role.OPS_READ_ONLY})
    public List<MerchantStore.Review> reviews(@PathVariable String merchantId) {
        return merchants.reviews(merchantId);
    }

    @PostMapping("/{merchantId}/api-keys")
    @ResponseStatus(HttpStatus.CREATED)
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_SUPPORT})
    public MerchantService.IssuedKey issue(@PathVariable String merchantId, @RequestBody KeyRequest request,
                                           HttpServletRequest http) {
        return merchants.issue(merchantId, request.name(), request.role(), request.scopes(), actor(http));
    }

    @PostMapping("/{merchantId}/api-keys/{id}/rotate")
    @ResponseStatus(HttpStatus.CREATED)
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_SUPPORT})
    public MerchantService.RotatedKey rotate(@PathVariable String merchantId, @PathVariable UUID id,
                                             @RequestBody(required = false) RotateKeyRequest request,
                                             HttpServletRequest http) {
        return merchants.rotateKey(merchantId, id, request == null ? null : request.graceSeconds(), actor(http));
    }

    @GetMapping("/{merchantId}/api-keys")
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_RISK, Operator.Role.OPS_FINANCE,
            Operator.Role.OPS_SUPPORT, Operator.Role.OPS_READ_ONLY})
    public List<MerchantStore.ApiKey> keys(@PathVariable String merchantId) {
        return merchants.keys(merchantId);
    }

    @DeleteMapping("/{merchantId}/api-keys/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_SUPPORT})
    public void revoke(@PathVariable String merchantId, @PathVariable UUID id, HttpServletRequest http) {
        merchants.revoke(merchantId, id, actor(http));
    }

    private static OperatorPrincipal actor(HttpServletRequest http) {
        return (OperatorPrincipal) http.getAttribute(OperatorPrincipal.REQUEST_ATTRIBUTE);
    }
}
