package io.meridian.financial.api;

import io.meridian.financial.application.PaymentService;
import io.meridian.financial.domain.JournalEntry;
import io.meridian.financial.domain.Payment;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/v1/merchants/{merchantId}/payments")
public class PaymentController {
    public record CreateRequest(long amountMinor, String currency, String scenario) {}
    public record CaptureRequest(Long amountMinor) {}
    private final PaymentService payments;

    public PaymentController(PaymentService payments) { this.payments = payments; }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Payment create(@PathVariable String merchantId, @RequestHeader("Idempotency-Key") String key,
                          @RequestBody CreateRequest request) {
        return payments.create(merchantId, key, request.amountMinor(), request.currency(), request.scenario());
    }

    @GetMapping("/{id}")
    public Payment get(@PathVariable String merchantId, @PathVariable UUID id) {
        return payments.get(merchantId, id);
    }

    @PostMapping("/{id}/authorize")
    public Payment authorize(@PathVariable String merchantId, @PathVariable UUID id,
                             @RequestHeader("Idempotency-Key") String key) {
        return payments.execute(merchantId, key, id, Payment.Operation.AUTHORIZE, null);
    }

    @PostMapping("/{id}/capture")
    public Payment capture(@PathVariable String merchantId, @PathVariable UUID id,
                           @RequestHeader("Idempotency-Key") String key, @RequestBody CaptureRequest request) {
        return payments.execute(merchantId, key, id, Payment.Operation.CAPTURE, request.amountMinor());
    }

    @PostMapping("/{id}/cancel")
    public Payment cancel(@PathVariable String merchantId, @PathVariable UUID id,
                          @RequestHeader("Idempotency-Key") String key) {
        return payments.execute(merchantId, key, id, Payment.Operation.CANCEL, null);
    }

    @GetMapping("/{id}/journal")
    public List<JournalEntry> journal(@PathVariable String merchantId, @PathVariable UUID id) {
        return payments.journal(merchantId, id);
    }
}
