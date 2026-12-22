package io.meridian.financial.api;

import io.meridian.financial.application.PaymentService;
import io.meridian.financial.domain.JournalEntry;
import io.meridian.financial.domain.Payment;
import io.meridian.financial.merchant.MerchantAccess;
import io.meridian.financial.persistence.FinancialStore;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/v2/merchants/{merchantId}/payments")
public class PaymentV2Controller {
    public record CreateV2Request(long amountMinor, String currency, String scenario,
                                  Payment.CaptureMode captureMode, Boolean scaRequired, Long authExpiresInSeconds) {}
    public record CaptureV2Request(Long amountMinor, Boolean finalCapture) {}
    public record ScaCompleteRequest(String outcome) {}
    public record PaymentDetailV2(UUID id, String merchantId, long amountMinor, String currency, String scenario,
                                  Payment.Status status, long authorizedMinor, long capturedMinor, long reversedMinor,
                                  long remainingCapturableMinor, Instant authExpiresAt, Payment.CaptureMode captureMode,
                                  boolean scaRequired, List<FinancialStore.CaptureRecord> captures,
                                  FinancialStore.ScaChallenge scaChallenge) {}
    public record PaymentPageV2(List<Payment> items, String nextCursor, boolean hasMore) {}

    private final PaymentService payments;

    public PaymentV2Controller(PaymentService payments) { this.payments = payments; }

    @MerchantAccess(write = true, legacy = true)
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public PaymentDetailV2 create(@PathVariable String merchantId, @RequestHeader("Idempotency-Key") String key,
                                  @RequestBody CreateV2Request request) {
        Payment p = payments.create(merchantId, key, request.amountMinor(), request.currency(), request.scenario(),
                request.captureMode(), Boolean.TRUE.equals(request.scaRequired()), request.authExpiresInSeconds());
        return detail(merchantId, p);
    }

    @MerchantAccess
    @GetMapping
    public PaymentPageV2 list(@PathVariable String merchantId,
                              @RequestParam(required = false) Payment.Status status,
                              @RequestParam(required = false) Instant from,
                              @RequestParam(required = false) Instant to,
                              @RequestParam(required = false) String cursor,
                              @RequestParam(defaultValue = "50") int limit) {
        PaymentService.PaymentPage page = payments.listPage(merchantId, status, from, to, cursor, limit);
        return new PaymentPageV2(page.items(), page.nextCursor(), page.hasMore());
    }

    @MerchantAccess(legacy = true)
    @GetMapping("/{id}")
    public PaymentDetailV2 get(@PathVariable String merchantId, @PathVariable UUID id) {
        return detail(merchantId, payments.get(merchantId, id));
    }

    @MerchantAccess(write = true, legacy = true)
    @PostMapping("/{id}/authorize")
    public PaymentDetailV2 authorize(@PathVariable String merchantId, @PathVariable UUID id,
                                     @RequestHeader("Idempotency-Key") String key) {
        return detail(merchantId, payments.execute(merchantId, key, id, Payment.Operation.AUTHORIZE, null));
    }

    @MerchantAccess(write = true, legacy = true)
    @PostMapping("/{id}/sca/complete")
    public PaymentDetailV2 completeSca(@PathVariable String merchantId, @PathVariable UUID id,
                                       @RequestHeader("Idempotency-Key") String key,
                                       @RequestBody ScaCompleteRequest request) {
        return detail(merchantId, payments.completeSca(merchantId, key, id, request == null ? null : request.outcome()));
    }

    @MerchantAccess(write = true, legacy = true)
    @PostMapping("/{id}/capture")
    public PaymentDetailV2 capture(@PathVariable String merchantId, @PathVariable UUID id,
                                   @RequestHeader("Idempotency-Key") String key,
                                   @RequestBody CaptureV2Request request) {
        return detail(merchantId, payments.execute(merchantId, key, id, Payment.Operation.CAPTURE,
                request == null ? null : request.amountMinor(),
                request != null && Boolean.TRUE.equals(request.finalCapture())));
    }

    @MerchantAccess(write = true, legacy = true)
    @PostMapping("/{id}/reverse")
    public PaymentDetailV2 reverse(@PathVariable String merchantId, @PathVariable UUID id,
                                   @RequestHeader("Idempotency-Key") String key) {
        return detail(merchantId, payments.execute(merchantId, key, id, Payment.Operation.REVERSE, null));
    }

    @MerchantAccess(write = true, legacy = true)
    @PostMapping("/{id}/cancel")
    public PaymentDetailV2 cancel(@PathVariable String merchantId, @PathVariable UUID id,
                                  @RequestHeader("Idempotency-Key") String key) {
        return detail(merchantId, payments.execute(merchantId, key, id, Payment.Operation.CANCEL, null));
    }

    @MerchantAccess(legacy = true)
    @GetMapping("/{id}/journal")
    public List<JournalEntry> journal(@PathVariable String merchantId, @PathVariable UUID id) {
        return payments.journal(merchantId, id);
    }

    private PaymentDetailV2 detail(String merchantId, Payment p) {
        return new PaymentDetailV2(
                p.id(), p.merchantId(), p.amountMinor(), p.currency(), p.scenario(),
                p.status(), p.authorizedMinor(), p.capturedMinor(), p.reversedMinor(),
                p.remainingCapturableMinor(), p.authExpiresAt(), p.captureMode(), p.scaRequired(),
                payments.captures(merchantId, p.id()),
                payments.scaChallenge(merchantId, p.id()).orElse(null));
    }
}
