package io.meridian.financial.risk;

import io.meridian.financial.domain.DomainException;

public record RiskPolicy(String merchantId, String currency, long maxAmountMinor, long reviewAmountMinor,
                         int velocityLimit, int windowSeconds, int revision) {
    public RiskPolicy {
        if (maxAmountMinor<=0 || reviewAmountMinor<=0 || reviewAmountMinor>maxAmountMinor
                || velocityLimit<1 || windowSeconds<1 || windowSeconds>86400) {
            throw new DomainException("invalid_risk_policy","Require positive thresholds, review at most maximum, and window up to 86400 seconds",400);
        }
    }

    public Decision evaluate(long amount, long previousAttempts) {
        if (amount > maxAmountMinor) return new Decision(RiskAssessment.Status.BLOCK, "AMOUNT_LIMIT");
        if (amount >= reviewAmountMinor) return new Decision(RiskAssessment.Status.REVIEW, "AMOUNT_REVIEW");
        if (previousAttempts >= velocityLimit) return new Decision(RiskAssessment.Status.REVIEW, "VELOCITY_REVIEW");
        return new Decision(RiskAssessment.Status.ALLOW, "POLICY_PASSED");
    }

    public record Decision(RiskAssessment.Status status, String reason) {}
}
