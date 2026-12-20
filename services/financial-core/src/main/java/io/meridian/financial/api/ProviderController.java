package io.meridian.financial.api;

import io.meridian.financial.application.PaymentService;
import io.meridian.financial.domain.DomainException;
import io.meridian.financial.domain.Payment;
import io.meridian.financial.provider.ProviderClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

@RestController
public class ProviderController {
    private final PaymentService payments;
    private final byte[] secret;

    public ProviderController(PaymentService payments, @Value("${meridian.provider-secret}") String secret) {
        this.payments = payments;
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
    }

    @PostMapping("/internal/v1/provider-callbacks")
    public Payment callback(@RequestHeader(value="X-Provider-Secret", defaultValue="") String supplied,
                            @RequestBody ProviderClient.Result result) {
        if (!MessageDigest.isEqual(secret, supplied.getBytes(StandardCharsets.UTF_8))) {
            throw new DomainException("unauthorized", "Invalid provider credentials", 401);
        }
        return payments.complete(result);
    }

    @GetMapping("/health")
    public Map<String, String> health() { return Map.of("status", "UP"); }
}
