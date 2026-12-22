package io.meridian.risk.risk;

import java.time.Instant;
import java.util.*;

public final class RiskEvaluator {
    private RiskEvaluator() {}

    public record TierConfig(String tier, int amountMultiplierBps, int velocityMultiplierBps) {
        public static TierConfig standard() {
            return new TierConfig("STANDARD", 10_000, 10_000);
        }
    }

    public record Context(UUID paymentId, String merchantId, String currency, long amountMinor, String country,
                          TierConfig tier, RiskPolicy basePolicy, List<RiskRule> rules,
                          long observedVelocity, long observedExposureMinor, Instant windowStart, Instant windowEnd) {}

    public record RuleHit(String ruleName, String ruleType, String action, boolean shadow, boolean triggered, String detail) {}

    public record Result(RiskAssessment.Status status, String reason, Map<String, Object> explanation,
                         List<String> shadowHits) {}

    public static Result evaluate(Context ctx) {
        RiskAssessment.Status finalStatus = RiskAssessment.Status.ALLOW;
        String finalReason = ctx.basePolicy() == null ? "NO_POLICY" : "POLICY_PASSED";
        List<RuleHit> hits = new ArrayList<>();
        List<String> shadowHits = new ArrayList<>();

        RiskPolicy effectivePolicy = ctx.basePolicy() == null
                ? null
                : ctx.basePolicy().withTier(ctx.tier().amountMultiplierBps(), ctx.tier().velocityMultiplierBps());

        if (effectivePolicy != null) {
            if (ctx.amountMinor() > effectivePolicy.maxAmountMinor()) {
                finalStatus = escalate(finalStatus, RiskAssessment.Status.BLOCK);
                finalReason = "AMOUNT_LIMIT";
                hits.add(new RuleHit("policy.max_amount", "AMOUNT_LIMIT", "BLOCK", false, true,
                        "amount=" + ctx.amountMinor() + " > max=" + effectivePolicy.maxAmountMinor()));
            } else if (ctx.amountMinor() >= effectivePolicy.reviewAmountMinor()) {
                finalStatus = escalate(finalStatus, RiskAssessment.Status.REVIEW);
                finalReason = "AMOUNT_REVIEW";
                hits.add(new RuleHit("policy.review_amount", "AMOUNT_LIMIT", "REVIEW", false, true,
                        "amount=" + ctx.amountMinor() + " >= review=" + effectivePolicy.reviewAmountMinor()));
            }
            if (ctx.observedVelocity() >= effectivePolicy.velocityLimit()) {
                if (finalStatus == RiskAssessment.Status.ALLOW) finalReason = "VELOCITY_REVIEW";
                finalStatus = escalate(finalStatus, RiskAssessment.Status.REVIEW);
                hits.add(new RuleHit("policy.velocity", "VELOCITY_LIMIT", "REVIEW", false, true,
                        "velocity=" + ctx.observedVelocity() + " >= limit=" + effectivePolicy.velocityLimit()));
            }
            long projectedExposure = ctx.observedExposureMinor() + ctx.amountMinor();
            if (effectivePolicy.maxExposureMinor() != null && projectedExposure > effectivePolicy.maxExposureMinor()) {
                if (finalStatus == RiskAssessment.Status.ALLOW) finalReason = "EXPOSURE_REVIEW";
                finalStatus = escalate(finalStatus, RiskAssessment.Status.REVIEW);
                hits.add(new RuleHit("policy.exposure", "EXPOSURE_LIMIT", "REVIEW", false, true,
                        "projectedExposure=" + projectedExposure + " > max=" + effectivePolicy.maxExposureMinor()));
            }
        }

        for (RiskRule rule : ctx.rules()) {
            if (!rule.enabled() || !rule.appliesToCurrency(ctx.currency())) continue;
            String detail = matchRule(rule, ctx);
            if (detail == null) continue;
            hits.add(new RuleHit(rule.name(), rule.ruleType().name(), rule.action().name(), rule.shadow(), true, detail));
            if (rule.shadow()) {
                shadowHits.add(rule.name());
            } else {
                RiskAssessment.Status desired = rule.action() == RiskRule.Action.BLOCK
                        ? RiskAssessment.Status.BLOCK : RiskAssessment.Status.REVIEW;
                if (desired == RiskAssessment.Status.BLOCK && finalStatus != RiskAssessment.Status.BLOCK) {
                    finalReason = "RULE_" + rule.name().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9_]", "_");
                } else if (desired == RiskAssessment.Status.REVIEW && finalStatus == RiskAssessment.Status.ALLOW) {
                    finalReason = "RULE_" + rule.name().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9_]", "_");
                }
                finalStatus = escalate(finalStatus, desired);
            }
        }

        Map<String, Object> explanation = new LinkedHashMap<>();
        explanation.put("decision", finalStatus.name());
        explanation.put("primaryReason", finalReason);
        explanation.put("merchantTier", ctx.tier().tier());
        explanation.put("amountMultiplierBps", ctx.tier().amountMultiplierBps());
        explanation.put("velocityMultiplierBps", ctx.tier().velocityMultiplierBps());
        explanation.put("observedVelocity", ctx.observedVelocity());
        explanation.put("observedExposureMinor", ctx.observedExposureMinor());
        explanation.put("projectedExposureMinor", ctx.observedExposureMinor() + ctx.amountMinor());
        explanation.put("windowStart", ctx.windowStart() == null ? null : ctx.windowStart().toString());
        explanation.put("windowEnd", ctx.windowEnd() == null ? null : ctx.windowEnd().toString());
        if (effectivePolicy != null) {
            Map<String, Object> policyView = new LinkedHashMap<>();
            policyView.put("revision", effectivePolicy.revision());
            policyView.put("effectiveMaxAmountMinor", effectivePolicy.maxAmountMinor());
            policyView.put("effectiveReviewAmountMinor", effectivePolicy.reviewAmountMinor());
            policyView.put("effectiveVelocityLimit", effectivePolicy.velocityLimit());
            policyView.put("windowSeconds", effectivePolicy.windowSeconds());
            policyView.put("effectiveMaxExposureMinor", effectivePolicy.maxExposureMinor());
            explanation.put("policy", policyView);
        }
        explanation.put("triggeredRules", hits);
        explanation.put("shadowRulesTriggered", shadowHits);
        return new Result(finalStatus, finalReason, explanation, List.copyOf(shadowHits));
    }

    private static String matchRule(RiskRule rule, Context ctx) {
        return switch (rule.ruleType()) {
            case AMOUNT_LIMIT -> ctx.amountMinor() > rule.thresholdMinor()
                    ? "amount=" + ctx.amountMinor() + " > threshold=" + rule.thresholdMinor() : null;
            case VELOCITY_LIMIT -> ctx.observedVelocity() >= rule.velocityLimit()
                    ? "velocity=" + ctx.observedVelocity() + " >= limit=" + rule.velocityLimit() : null;
            case EXPOSURE_LIMIT -> {
                long projected = ctx.observedExposureMinor() + ctx.amountMinor();
                yield projected > rule.thresholdMinor()
                        ? "projectedExposure=" + projected + " > threshold=" + rule.thresholdMinor() : null;
            }
            case COUNTRY_ALLOWLIST -> {
                String country = ctx.country() == null ? "" : ctx.country().toUpperCase(Locale.ROOT);
                yield !country.isBlank() && !rule.values().contains(country)
                        ? "country=" + country + " not in allowlist " + rule.values() : null;
            }
            case COUNTRY_DENYLIST -> {
                String country = ctx.country() == null ? "" : ctx.country().toUpperCase(Locale.ROOT);
                yield !country.isBlank() && rule.values().contains(country)
                        ? "country=" + country + " matched denylist" : null;
            }
            case CURRENCY_DENYLIST -> rule.values().contains(ctx.currency().toUpperCase(Locale.ROOT))
                    ? "currency=" + ctx.currency() + " matched denylist" : null;
        };
    }

    private static RiskAssessment.Status escalate(RiskAssessment.Status current, RiskAssessment.Status candidate) {
        if (current == RiskAssessment.Status.BLOCK || candidate == RiskAssessment.Status.BLOCK) {
            return RiskAssessment.Status.BLOCK;
        }
        if (current == RiskAssessment.Status.REVIEW || candidate == RiskAssessment.Status.REVIEW) {
            return RiskAssessment.Status.REVIEW;
        }
        return RiskAssessment.Status.ALLOW;
    }
}
