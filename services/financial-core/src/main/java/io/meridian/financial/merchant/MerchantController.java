package io.meridian.financial.merchant;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

@RestController
@OpsAccess
@RequestMapping("/ops/v1/merchants")
public class MerchantController {
    public record CreateRequest(String merchantId, String legalName, String country) {}
    public record ReviewRequest(String reason) {}
    public record KeyRequest(String name, Merchant.Role role) {}

    private final MerchantService merchants;

    public MerchantController(MerchantService merchants) { this.merchants = merchants; }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Merchant create(@RequestBody CreateRequest request) {
        return merchants.create(request.merchantId(), request.legalName(), request.country());
    }

    @GetMapping
    public List<Merchant> list(@RequestParam(required=false) Merchant.Status status,@RequestParam(defaultValue="100") int limit) {
        return merchants.list(status,limit);
    }

    @GetMapping("/{merchantId}")
    public Merchant get(@PathVariable String merchantId) { return merchants.get(merchantId); }

    @PostMapping("/{merchantId}/{action:submit|approve|reject|suspend|resume}")
    public Merchant transition(@PathVariable String merchantId, @PathVariable String action,
                               @RequestBody(required=false) ReviewRequest request) {
        return merchants.transition(merchantId, Merchant.Action.valueOf(action.toUpperCase(Locale.ROOT)),
                request == null ? null : request.reason());
    }

    @GetMapping("/{merchantId}/reviews")
    public List<MerchantStore.Review> reviews(@PathVariable String merchantId) { return merchants.reviews(merchantId); }

    @PostMapping("/{merchantId}/api-keys")
    @ResponseStatus(HttpStatus.CREATED)
    public MerchantService.IssuedKey issue(@PathVariable String merchantId, @RequestBody KeyRequest request) {
        return merchants.issue(merchantId, request.name(), request.role());
    }

    @GetMapping("/{merchantId}/api-keys")
    public List<MerchantStore.ApiKey> keys(@PathVariable String merchantId) { return merchants.keys(merchantId); }

    @DeleteMapping("/{merchantId}/api-keys/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@PathVariable String merchantId, @PathVariable UUID id) { merchants.revoke(merchantId, id); }
}
