package io.meridian.settlement.pricing;

import io.meridian.settlement.domain.DomainException;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

public final class FeeEngine {
    private FeeEngine() {}

    public record FeeTier(UUID id, String merchantId, String currency, int interchangeBps, int processingBps,
                          long fixedFeeMinor, long monthlyVolumeThresholdMinor, String updatedBy, Instant updatedAt) {
        public FeeTier {
            if (interchangeBps < 0 || interchangeBps > 5000 || processingBps < 0 || processingBps > 5000
                    || fixedFeeMinor < 0 || monthlyVolumeThresholdMinor < 0) {
                throw new DomainException("invalid_fee_schedule", "Invalid fee schedule rates or thresholds", 400);
            }
        }
    }

    public record FeeBreakdown(long grossMinor, int paymentCount, long monthlyVolumeMinor,
                               long appliedThresholdMinor, int interchangeBps, int processingBps,
                               long interchangeFeeMinor, long processingFeeMinor, long fixedFeeMinor,
                               long totalFeeMinor) {}

    public static FeeBreakdown calculate(long grossMinor, int paymentCount, long monthlyVolumeMinor, List<FeeTier> tiers) {
        if (grossMinor <= 0 || paymentCount < 1 || monthlyVolumeMinor < 0) {
            throw new DomainException("invalid_fee_request", "Positive grossMinor, paymentCount and nonnegative volume required", 400);
        }
        if (tiers == null || tiers.isEmpty()) {
            return new FeeBreakdown(grossMinor, paymentCount, monthlyVolumeMinor, 0, 0, 0, 0, 0, 0, 0);
        }
        FeeTier selected = tiers.stream()
                .filter(t -> monthlyVolumeMinor >= t.monthlyVolumeThresholdMinor())
                .max(Comparator.comparingLong(FeeTier::monthlyVolumeThresholdMinor))
                .orElseGet(() -> tiers.stream()
                        .min(Comparator.comparingLong(FeeTier::monthlyVolumeThresholdMinor))
                        .orElseThrow());

        long interchange = bps(grossMinor, selected.interchangeBps());
        long processing = bps(grossMinor, selected.processingBps());
        long fixed = Math.multiplyExact(selected.fixedFeeMinor(), paymentCount);
        long total = Math.addExact(Math.addExact(interchange, processing), fixed);
        if (total > grossMinor) {
            // Cap total fees at gross settlement proceeds so net proceeds remain nonnegative.
            long remaining = grossMinor;
            interchange = Math.min(interchange, remaining);
            remaining -= interchange;
            processing = Math.min(processing, remaining);
            remaining -= processing;
            fixed = Math.min(fixed, remaining);
            total = grossMinor;
        }
        return new FeeBreakdown(grossMinor, paymentCount, monthlyVolumeMinor, selected.monthlyVolumeThresholdMinor(),
                selected.interchangeBps(), selected.processingBps(), interchange, processing, fixed, total);
    }

    public static long bps(long amountMinor, int basisPoints) {
        if (basisPoints <= 0 || amountMinor <= 0) return 0;
        // Exact integer half-up rounding in basis points (10,000 bps = 100%).
        return Math.addExact(Math.multiplyExact(amountMinor, basisPoints), 5_000L) / 10_000L;
    }
}
