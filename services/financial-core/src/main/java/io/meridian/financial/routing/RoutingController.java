package io.meridian.financial.routing;

import io.meridian.financial.domain.DomainException;
import io.meridian.financial.merchant.MerchantAccess;
import io.meridian.financial.merchant.MerchantService;
import io.meridian.financial.merchant.OpsAccess;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.Currency;
import java.util.List;
import java.util.UUID;

import static io.meridian.financial.routing.ProviderRoute.*;

@RestController
public class RoutingController {
    public record RouteRequest(Provider provider) {}
    public record CreateRuleRequest(String currency, Integer priority, Long minAmountMinor, Long maxAmountMinor,
                                    Provider primaryProvider, Provider fallbackProvider) {}

    private final RoutingStore routes;
    private final MerchantService merchants;

    public RoutingController(RoutingStore routes, MerchantService merchants) {
        this.routes = routes;
        this.merchants = merchants;
    }

    @OpsAccess
    @PutMapping("/ops/v1/merchants/{merchantId}/provider-routes/{currency}")
    public Route configure(@PathVariable String merchantId, @PathVariable String currency,
                           @RequestBody RouteRequest request,
                           @RequestHeader(value = "X-Ops-Actor", required = false) String actor) {
        merchants.get(merchantId);
        validateProviderCurrency(currency, request == null ? null : request.provider());
        return routes.configure(merchantId, currency, request.provider(), actor);
    }

    @OpsAccess
    @GetMapping("/ops/v1/merchants/{merchantId}/provider-routes")
    public List<Route> list(@PathVariable String merchantId) {
        merchants.get(merchantId);
        return routes.routes(merchantId);
    }

    @OpsAccess
    @GetMapping("/ops/v1/merchants/{merchantId}/provider-routes/history")
    public List<RouteAudit> history(@PathVariable String merchantId,
                                    @RequestParam(required = false) String currency,
                                    @RequestParam(defaultValue = "100") int limit) {
        merchants.get(merchantId);
        if (limit < 1 || limit > 200) {
            throw new DomainException("invalid_limit", "Limit must be 1 through 200", 400);
        }
        return routes.history(merchantId, currency, limit);
    }

    @OpsAccess
    @PostMapping("/ops/v1/merchants/{merchantId}/provider-routing-rules")
    @ResponseStatus(HttpStatus.CREATED)
    public RoutingRule createRule(@PathVariable String merchantId, @RequestBody CreateRuleRequest request,
                                  @RequestHeader(value = "X-Ops-Actor", required = false) String actor) {
        merchants.get(merchantId);
        if (request == null || request.currency() == null || request.primaryProvider() == null) {
            throw new DomainException("invalid_routing_rule", "Currency and primaryProvider are required", 400);
        }
        validateProviderCurrency(request.currency(), request.primaryProvider());
        if (request.fallbackProvider() != null) {
            validateProviderCurrency(request.currency(), request.fallbackProvider());
            if (request.fallbackProvider() == request.primaryProvider()) {
                throw new DomainException("invalid_routing_rule", "Fallback provider must differ from primary provider", 400);
            }
        }
        int priority = request.priority() == null ? 100 : request.priority();
        long minAmount = request.minAmountMinor() == null ? 0L : request.minAmountMinor();
        Long maxAmount = request.maxAmountMinor();
        if (priority < 1 || priority > 1000 || minAmount < 0 || (maxAmount != null && maxAmount < minAmount)) {
            throw new DomainException("invalid_routing_rule", "Invalid priority or amount range", 400);
        }
        return routes.createRule(merchantId, request.currency(), priority, minAmount, maxAmount,
                request.primaryProvider(), request.fallbackProvider(), actor);
    }

    @OpsAccess
    @GetMapping("/ops/v1/merchants/{merchantId}/provider-routing-rules")
    public List<RoutingRule> listRules(@PathVariable String merchantId,
                                       @RequestParam(required = false) String currency) {
        merchants.get(merchantId);
        return routes.rules(merchantId, currency);
    }

    @OpsAccess
    @DeleteMapping("/ops/v1/merchants/{merchantId}/provider-routing-rules/{ruleId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteRule(@PathVariable String merchantId, @PathVariable UUID ruleId,
                           @RequestHeader(value = "X-Ops-Actor", required = false) String actor) {
        merchants.get(merchantId);
        if (!routes.deleteRule(merchantId, ruleId, actor)) {
            throw new DomainException("routing_rule_not_found", "Routing rule not found", 404);
        }
    }

    @MerchantAccess
    @GetMapping("/v1/merchants/{merchantId}/payments/{id}/provider")
    public Assignment assignment(@PathVariable String merchantId, @PathVariable UUID id) {
        return routes.assignment(merchantId, id)
                .orElseThrow(() -> new DomainException("payment_not_found", "Payment not found", 404));
    }

    private void validateProviderCurrency(String currency, Provider provider) {
        try {
            if (currency == null || !currency.matches("[A-Z]{3}")
                    || Currency.getInstance(currency).getDefaultFractionDigits() < 0
                    || provider == null || !provider.supports(currency)) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException e) {
            throw new DomainException("unsupported_provider_currency", "Provider does not support the requested currency", 400);
        }
    }
}
