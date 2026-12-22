package io.meridian.financial.api;

import io.meridian.financial.application.PaymentService;
import io.meridian.financial.domain.Payment;
import io.meridian.financial.merchant.OpsAccess;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;

@RestController
@OpsAccess
public class OperationsPaymentController {
    private final PaymentService payments;

    public OperationsPaymentController(PaymentService payments) { this.payments = payments; }

    @GetMapping("/ops/v1/merchants/{merchantId}/payments")
    public List<Payment> list(@PathVariable String merchantId,
                              @RequestParam(required = false) Payment.Status status,
                              @RequestParam(required = false) Instant from,
                              @RequestParam(required = false) Instant to,
                              @RequestParam(required = false) String cursor,
                              @RequestParam(defaultValue = "100") int limit) {
        return payments.listPage(merchantId, status, from, to, cursor, limit).items();
    }

    @PostMapping("/ops/v1/payments/expire-stale")
    public Map<String, Object> expireStale(@RequestParam(defaultValue = "100") int limit) {
        List<Payment> expired = payments.expireStale(limit);
        return Map.of("expiredCount", expired.size(), "paymentIds", expired.stream().map(Payment::id).toList());
    }
}
