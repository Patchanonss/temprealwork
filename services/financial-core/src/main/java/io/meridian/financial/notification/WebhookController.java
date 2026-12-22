package io.meridian.financial.notification;

import io.meridian.financial.merchant.MerchantAccess;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

import static io.meridian.financial.notification.WebhookModels.*;

@RestController
@RequestMapping("/v1/merchants/{merchantId}/webhook-subscriptions")
public class WebhookController {
    public record CreateRequest(String name,String url,List<String> eventTypes) {}
    private final WebhookService webhooks;
    public WebhookController(WebhookService webhooks) { this.webhooks=webhooks; }

    @MerchantAccess(admin=true)
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public CreatedSubscription create(@PathVariable String merchantId,@RequestBody CreateRequest request) {
        return webhooks.create(merchantId,request.name(),request.url(),request.eventTypes());
    }
    @MerchantAccess(admin=true)
    @GetMapping
    public List<Subscription> list(@PathVariable String merchantId) { return webhooks.subscriptions(merchantId); }
    @MerchantAccess(admin=true)
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void disable(@PathVariable String merchantId,@PathVariable UUID id) { webhooks.disable(merchantId,id); }
    @MerchantAccess(admin=true)
    @GetMapping("/{id}/deliveries")
    public List<Delivery> deliveries(@PathVariable String merchantId,@PathVariable UUID id,
                                     @RequestParam(required=false) Status status,
                                     @RequestParam(required=false) java.time.Instant from,
                                     @RequestParam(required=false) java.time.Instant to,
                                     @RequestParam(required=false) String cursor,
                                     @RequestParam(defaultValue="100") int limit) {
        return webhooks.deliveries(merchantId,id,status,from,to,cursor,limit);
    }
    @MerchantAccess(admin=true)
    @GetMapping("/{id}/deliveries/{deliveryId}/attempts")
    public List<Attempt> attempts(@PathVariable String merchantId,@PathVariable UUID id,@PathVariable UUID deliveryId) {
        return webhooks.attempts(merchantId,id,deliveryId);
    }
    @MerchantAccess(admin=true)
    @PostMapping("/{id}/deliveries/{deliveryId}/retry")
    public Delivery retry(@PathVariable String merchantId,@PathVariable UUID id,@PathVariable UUID deliveryId) {
        return webhooks.retry(merchantId,id,deliveryId);
    }
}
