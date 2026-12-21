package io.meridian.financial.routing;

import io.meridian.financial.domain.DomainException;
import io.meridian.financial.merchant.MerchantAccess;
import io.meridian.financial.merchant.MerchantService;
import io.meridian.financial.merchant.OpsAccess;
import org.springframework.web.bind.annotation.*;

import java.util.Currency;
import java.util.List;
import java.util.UUID;

import static io.meridian.financial.routing.ProviderRoute.*;

@RestController
public class RoutingController {
    public record RouteRequest(Provider provider) {}
    private final RoutingStore routes;
    private final MerchantService merchants;
    public RoutingController(RoutingStore routes,MerchantService merchants) { this.routes=routes;this.merchants=merchants; }

    @OpsAccess
    @PutMapping("/ops/v1/merchants/{merchantId}/provider-routes/{currency}")
    public Route configure(@PathVariable String merchantId,@PathVariable String currency,@RequestBody RouteRequest request) {
        merchants.get(merchantId);
        try {
            if (!currency.matches("[A-Z]{3}") || Currency.getInstance(currency).getDefaultFractionDigits()<0
                    || request.provider()==null || !request.provider().supports(currency)) throw new IllegalArgumentException();
        } catch (IllegalArgumentException e) {
            throw new DomainException("unsupported_provider_currency","Provider does not support the requested currency",400);
        }
        return routes.configure(merchantId,currency,request.provider());
    }

    @OpsAccess
    @GetMapping("/ops/v1/merchants/{merchantId}/provider-routes")
    public List<Route> list(@PathVariable String merchantId) { merchants.get(merchantId);return routes.routes(merchantId); }

    @MerchantAccess
    @GetMapping("/v1/merchants/{merchantId}/payments/{id}/provider")
    public Assignment assignment(@PathVariable String merchantId,@PathVariable UUID id) {
        return routes.assignment(merchantId,id).orElseThrow(()->new DomainException("payment_not_found","Payment not found",404));
    }
}
