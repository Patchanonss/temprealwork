package io.meridian.settlement.settlement;

import io.meridian.settlement.auth.MerchantReadAccess;
import io.meridian.settlement.auth.OperatorPrincipal;
import io.meridian.settlement.auth.OpsAccess;
import io.meridian.settlement.domain.DomainException;
import io.meridian.settlement.ledger.OperationalLedger;
import io.meridian.settlement.pricing.FeeEngine;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
public class SettlementController {
    public record FeeTierRequest(String currency, int interchangeBps, int processingBps,
                                 long fixedFeeMinor, long monthlyVolumeThresholdMinor) {}
    public record FeeCalcRequest(String currency, long grossMinor, int paymentCount) {}
    public record ReservePolicyRequest(String currency, int reserveBps, int holdDays, boolean enabled) {}
    public record ScheduleRequest(String currency, int cutoffMinutes, long minBatchMinor, boolean enabled) {}
    public record RunBatchRequest(String currency, List<UUID> paymentIds) {}
    public record PlaceHoldRequest(String currency, long amountMinor, String reason) {}
    public record ReleaseHoldRequest(String reason) {}
    public record SyncCaptureRequest(UUID paymentId, String merchantId, String currency, long capturedMinor, Instant capturedAt) {}

    private final SettlementService settlements;
    private final byte[] internalSecret;

    public SettlementController(SettlementService settlements,
                                @Value("${meridian.internal-secret:local-internal-secret}") String internalSecret) {
        this.settlements = settlements;
        this.internalSecret = internalSecret.getBytes(StandardCharsets.UTF_8);
    }

    @PostMapping("/internal/v1/settlements/sync-capture")
    public Map<String, Object> syncCapture(@RequestHeader(value = "X-Internal-Secret", required = false) String secret,
                                           @RequestBody SyncCaptureRequest r) {
        if (secret == null || !MessageDigest.isEqual(internalSecret, secret.getBytes(StandardCharsets.UTF_8))) {
            throw new DomainException("unauthorized", "Internal credentials required", 401);
        }
        boolean created = settlements.syncCapture(r.paymentId(), r.merchantId(), r.currency(), r.capturedMinor(), r.capturedAt());
        return Map.of("paymentId", r.paymentId().toString(), "synced", true, "created", created);
    }

    @GetMapping("/ops/v1/merchants/{merchantId}/fee-schedule")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_FINANCE", "OPS_READ_ONLY"})
    public List<FeeEngine.FeeTier> feeSchedule(@PathVariable String merchantId, @RequestParam String currency) {
        return settlements.feeSchedule(merchantId, currency);
    }

    @PutMapping("/ops/v1/merchants/{merchantId}/fee-schedule")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_FINANCE"})
    public FeeEngine.FeeTier saveFeeTier(@PathVariable String merchantId, @RequestBody FeeTierRequest r,
                                         HttpServletRequest http) {
        return settlements.saveFeeTier(merchantId, r.currency(), r.interchangeBps(), r.processingBps(),
                r.fixedFeeMinor(), r.monthlyVolumeThresholdMinor(), actor(http));
    }

    @PostMapping("/ops/v1/merchants/{merchantId}/fees/calculate")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_FINANCE", "OPS_SUPPORT", "OPS_READ_ONLY"})
    public FeeEngine.FeeBreakdown calculateFees(@PathVariable String merchantId, @RequestBody FeeCalcRequest r) {
        return settlements.previewFees(merchantId, r.currency(), r.grossMinor(), r.paymentCount());
    }

    @GetMapping("/ops/v1/merchants/{merchantId}/reserve-policy")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_FINANCE", "OPS_RISK", "OPS_READ_ONLY"})
    public SettlementStore.ReservePolicy reservePolicy(@PathVariable String merchantId, @RequestParam String currency) {
        return settlements.reservePolicy(merchantId, currency);
    }

    @PutMapping("/ops/v1/merchants/{merchantId}/reserve-policy")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_FINANCE", "OPS_RISK"})
    public SettlementStore.ReservePolicy saveReservePolicy(@PathVariable String merchantId, @RequestBody ReservePolicyRequest r,
                                                           HttpServletRequest http) {
        return settlements.saveReservePolicy(merchantId, r.currency(), r.reserveBps(), r.holdDays(), r.enabled(), actor(http));
    }

    @GetMapping("/ops/v1/merchants/{merchantId}/reserves")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_FINANCE", "OPS_RISK", "OPS_READ_ONLY"})
    public List<SettlementStore.RollingReserve> reserves(@PathVariable String merchantId,
                                                         @RequestParam(defaultValue = "100") int limit) {
        return settlements.reserves(merchantId, limit);
    }

    @PostMapping("/ops/v1/merchants/{merchantId}/reserves/release-due")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_FINANCE"})
    public List<SettlementStore.RollingReserve> releaseDue(@PathVariable String merchantId) {
        return settlements.releaseDueReserves(merchantId);
    }

    @GetMapping("/ops/v1/merchants/{merchantId}/holds")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_FINANCE", "OPS_RISK", "OPS_READ_ONLY"})
    public List<SettlementStore.ManualHold> holds(@PathVariable String merchantId,
                                                  @RequestParam(defaultValue = "100") int limit) {
        return settlements.holds(merchantId, limit);
    }

    @PostMapping("/ops/v1/merchants/{merchantId}/holds")
    @ResponseStatus(HttpStatus.CREATED)
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_FINANCE", "OPS_RISK"})
    public SettlementStore.ManualHold placeHold(@PathVariable String merchantId, @RequestBody PlaceHoldRequest r,
                                                HttpServletRequest http) {
        return settlements.placeHold(merchantId, r.currency(), r.amountMinor(), r.reason(), actor(http));
    }

    @PostMapping("/ops/v1/merchants/{merchantId}/holds/{holdId}/release")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_FINANCE"})
    public SettlementStore.ManualHold releaseHold(@PathVariable String merchantId, @PathVariable UUID holdId,
                                                  @RequestBody ReleaseHoldRequest r, HttpServletRequest http) {
        return settlements.releaseHold(merchantId, holdId, r.reason(), actor(http));
    }

    @GetMapping("/ops/v1/merchants/{merchantId}/settlement-schedule")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_FINANCE", "OPS_READ_ONLY"})
    public SettlementStore.SettlementSchedule schedule(@PathVariable String merchantId, @RequestParam String currency) {
        return settlements.schedule(merchantId, currency);
    }

    @PutMapping("/ops/v1/merchants/{merchantId}/settlement-schedule")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_FINANCE"})
    public SettlementStore.SettlementSchedule saveSchedule(@PathVariable String merchantId, @RequestBody ScheduleRequest r,
                                                           HttpServletRequest http) {
        return settlements.saveSchedule(merchantId, r.currency(), r.cutoffMinutes(), r.minBatchMinor(), r.enabled(), actor(http));
    }

    @GetMapping("/ops/v1/merchants/{merchantId}/settlement-batches")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_FINANCE", "OPS_READ_ONLY"})
    public List<SettlementStore.SettlementBatch> batches(@PathVariable String merchantId,
                                                         @RequestParam(defaultValue = "100") int limit) {
        return settlements.batches(merchantId, limit);
    }

    @PostMapping("/ops/v1/merchants/{merchantId}/settlement-batches/run")
    @ResponseStatus(HttpStatus.CREATED)
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_FINANCE"})
    public SettlementStore.SettlementBatch runBatch(@PathVariable String merchantId,
                                                    @RequestHeader("Idempotency-Key") String key,
                                                    @RequestBody RunBatchRequest r, HttpServletRequest http) {
        return settlements.runBatch(merchantId, key, r.currency(), "MANUAL", r.paymentIds(), actor(http));
    }

    @GetMapping("/ops/v1/merchants/{merchantId}/ledger/entries")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_FINANCE", "OPS_READ_ONLY"})
    public List<OperationalLedger.JournalEntry> ledger(@PathVariable String merchantId,
                                                       @RequestParam(defaultValue = "100") int limit) {
        return settlements.ledgerEntries(merchantId, limit);
    }

    @MerchantReadAccess
    @GetMapping("/v1/merchants/{merchantId}/balances/{currency}/extended")
    public OperationalLedger.ExtendedBalance extendedBalance(@PathVariable String merchantId, @PathVariable String currency) {
        return settlements.extendedBalance(merchantId, currency);
    }

    @MerchantReadAccess
    @GetMapping("/v1/merchants/{merchantId}/payments/{paymentId}/refund-allocation")
    public SettlementService.RefundAllocation refundAllocation(@PathVariable String merchantId, @PathVariable UUID paymentId) {
        return settlements.refundAllocation(merchantId, paymentId);
    }

    @MerchantReadAccess
    @GetMapping("/v1/merchants/{merchantId}/reserves")
    public List<SettlementStore.RollingReserve> merchantReserves(@PathVariable String merchantId,
                                                                 @RequestParam(defaultValue = "100") int limit) {
        return settlements.reserves(merchantId, limit);
    }

    @MerchantReadAccess
    @GetMapping("/v1/merchants/{merchantId}/holds")
    public List<SettlementStore.ManualHold> merchantHolds(@PathVariable String merchantId,
                                                          @RequestParam(defaultValue = "100") int limit) {
        return settlements.holds(merchantId, limit);
    }

    private static String actor(HttpServletRequest http) {
        OperatorPrincipal p = (OperatorPrincipal) http.getAttribute(OperatorPrincipal.REQUEST_ATTRIBUTE);
        return p == null ? "unknown" : p.actorId();
    }
}
