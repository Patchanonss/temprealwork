package io.meridian.risk.risk;

import io.meridian.risk.domain.DomainException;

public record RiskPolicy(String merchantId, String currency, long maxAmountMinor, long reviewAmountMinor,
                         int velocityLimit, int windowSeconds, Long maxExposureMinor, int revision) {
    public RiskPolicy {
        if (maxAmountMinor <= 0 || reviewAmountMinor <= 0 || reviewAmountMinor > maxAmountMinor
                || velocityLimit < 1 || windowSeconds < 1 || windowSeconds > 86400
                || (maxExposureMinor != null && maxExposureMinor <= 0)) {
            throw new DomainException("invalid_risk_policy",
                    "Require positive thresholds, review at most maximum, positive exposure limit and window up to 86400 seconds", 400);
        }
    }

    public RiskPolicy withTier(int amountMultiplierBps, int velocityMultiplierBps) {
        long effectiveMax = scale(maxAmountMinor, amountMultiplierBps);
        long effectiveReview = Math.min(effectiveMax, scale(reviewAmountMinor, amountMultiplierBps));
        int effectiveVelocity = (int) Math.max(1L, Math.min(Integer.MAX_VALUE, scale(velocityLimit, velocityMultiplierBps)));
        Long effectiveExposure = maxExposureMinor == null ? null : scale(maxExposureMinor, amountMultiplierBps);
        return new RiskPolicy(merchantId, currency, effectiveMax, effectiveReview,
                effectiveVelocity, windowSeconds, effectiveExposure, revision);
    }

    private static long scale(long base, int bps) {
        // Exact integer arithmetic with ceiling protection against zeroing small thresholds.
        long scaled = Math.multiplyExact(base, bps) / 10_000L;
        return Math.max(1L, scaled);
    }

    public record Decision(RiskAssessment.Status status, String reason) {}
}
