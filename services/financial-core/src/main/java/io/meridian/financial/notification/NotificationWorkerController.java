package io.meridian.financial.notification;

import io.meridian.financial.domain.DomainException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.UUID;

import static io.meridian.financial.notification.WebhookModels.*;

@RestController
@RequestMapping("/internal/v1/notifications")
public class NotificationWorkerController {
    public record ClaimRequest(int limit) {}
    private final WebhookService webhooks;
    private final byte[] secret;

    public NotificationWorkerController(WebhookService webhooks,@Value("${meridian.notification-secret}") String secret) {
        if (secret.isBlank()) throw new IllegalArgumentException("Notification secret required");
        this.webhooks=webhooks; this.secret=secret.getBytes(StandardCharsets.UTF_8);
    }
    @PostMapping("/claim")
    public List<Lease> claim(@RequestHeader(value="X-Notification-Secret",required=false) String supplied,@RequestBody ClaimRequest request) {
        authenticate(supplied); return webhooks.claim(request.limit());
    }
    @PostMapping("/{id}/complete")
    public Delivery complete(@RequestHeader(value="X-Notification-Secret",required=false) String supplied,
                             @PathVariable UUID id,@RequestBody Result result) {
        authenticate(supplied); return webhooks.complete(id,result);
    }
    private void authenticate(String supplied) {
        if (supplied==null || !MessageDigest.isEqual(secret,supplied.getBytes(StandardCharsets.UTF_8))) {
            throw new DomainException("unauthorized","Invalid notification worker credentials",401);
        }
    }
}
