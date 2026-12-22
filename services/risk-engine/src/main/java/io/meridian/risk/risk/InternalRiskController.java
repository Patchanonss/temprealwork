package io.meridian.risk.risk;

import io.meridian.risk.domain.DomainException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

@RestController
@RequestMapping("/internal/v1/risk")
public class InternalRiskController {
    public record EvaluateRequest(UUID paymentId, String merchantId, String currency, long amountMinor, String country) {}

    private final RiskService risk;
    private final byte[] internalSecret;

    public InternalRiskController(RiskService risk,
                                  @Value("${meridian.internal-secret:local-internal-secret}") String internalSecret) {
        this.risk = risk;
        this.internalSecret = internalSecret.getBytes(StandardCharsets.UTF_8);
    }

    @PostMapping("/evaluate")
    public RiskAssessment evaluate(@RequestHeader(value = "X-Internal-Secret", required = false) String secret,
                                   @RequestBody EvaluateRequest request) {
        if (secret == null || !MessageDigest.isEqual(internalSecret, secret.getBytes(StandardCharsets.UTF_8))) {
            throw new DomainException("unauthorized", "Internal service credentials required", 401);
        }
        return risk.evaluate(request.paymentId(), request.merchantId(), request.currency(),
                request.amountMinor(), request.country());
    }
}
