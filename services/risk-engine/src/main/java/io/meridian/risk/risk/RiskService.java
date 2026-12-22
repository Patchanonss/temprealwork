package io.meridian.risk.risk;

import io.meridian.risk.domain.DomainException;
import io.meridian.risk.outbox.OutboxStore;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.*;

@Service
public class RiskService {
    private static final int DEFAULT_WINDOW_SECONDS = 3600;
    private final RiskStore store;
    private final OutboxStore outbox;
    private final TransactionTemplate tx;

    public RiskService(RiskStore store, OutboxStore outbox, TransactionTemplate tx) {
        this.store = store;
        this.outbox = outbox;
        this.tx = tx;
    }

    public RiskPolicy configure(String merchant, String currency, long max, long review,
                                int velocity, int window, Long maxExposure, String actorId) {
        validateCurrency(currency);
        RiskPolicy proposed = new RiskPolicy(merchant, currency, max, review, velocity, window, maxExposure, 0);
        return tx.execute(t -> {
            store.lock(merchant, currency);
            RiskPolicy saved = store.savePolicy(proposed);
            outbox.append(merchant, "risk.policy_updated", "RISK_POLICY", merchant + ":" + currency, actorId, Map.of(
                    "currency", currency,
                    "policyRevision", saved.revision()));
            return saved;
        });
    }

    public RiskPolicy policy(String merchant, String currency) {
        return store.policy(merchant, currency)
                .orElseThrow(() -> new DomainException("risk_policy_not_found", "Risk policy not found", 404));
    }

    public RiskEvaluator.TierConfig configureTier(String merchant, String tier, Integer amountBps,
                                                  Integer velocityBps, String actorId) {
        if (tier == null || !Set.of("STANDARD", "GROWTH", "ENTERPRISE", "HIGH_RISK").contains(tier)) {
            throw new DomainException("invalid_risk_tier", "Tier must be STANDARD, GROWTH, ENTERPRISE or HIGH_RISK", 400);
        }
        int amtBps = amountBps != null ? amountBps : defaultAmountMultiplier(tier);
        int velBps = velocityBps != null ? velocityBps : defaultVelocityMultiplier(tier);
        if (amtBps < 100 || amtBps > 100_000 || velBps < 100 || velBps > 100_000) {
            throw new DomainException("invalid_multiplier", "Multipliers must be 100 through 100000 bps", 400);
        }
        return store.saveTier(merchant, tier, amtBps, velBps, actorId);
    }

    public RiskEvaluator.TierConfig tier(String merchant) {
        return store.tier(merchant);
    }

    public List<RiskRule> rules(String merchant) {
        return store.rules(merchant);
    }

    public RiskRule saveRule(RiskRule rule, String actorId) {
        return tx.execute(t -> {
            RiskRule saved = store.saveRule(rule);
            outbox.append(rule.merchantId(), "risk.rule_updated", "RISK_RULE", saved.id().toString(), actorId, Map.of(
                    "ruleName", saved.name(),
                    "ruleType", saved.ruleType().name(),
                    "shadow", saved.shadow()));
            return saved;
        });
    }

    public void deleteRule(String merchant, UUID ruleId) {
        if (!store.deleteRule(merchant, ruleId)) {
            throw new DomainException("risk_rule_not_found", "Risk rule not found", 404);
        }
    }

    public RiskAssessment evaluate(UUID paymentId, String merchantId, String currency, long amountMinor, String country) {
        validateCurrency(currency);
        if (paymentId == null || merchantId == null || merchantId.isBlank() || amountMinor <= 0) {
            throw new DomainException("invalid_evaluation_request", "Valid paymentId, merchantId, currency and amountMinor required", 400);
        }
        String normalizedCountry = country == null || country.isBlank() ? null : country.strip().toUpperCase(Locale.ROOT);
        return tx.execute(t -> {
            store.lock(merchantId, currency);
            var existing = store.payment(paymentId);
            if (existing.isPresent()) return existing.get();

            RiskPolicy policy = store.policy(merchantId, currency).orElse(null);
            RiskEvaluator.TierConfig tier = store.tier(merchantId);
            List<RiskRule> rules = store.rules(merchantId);

            int window = policy != null ? policy.windowSeconds() : maxRuleWindow(rules, currency);
            Instant now = Instant.now();
            Instant windowStart = now.minusSeconds(window);
            long velocity = store.velocity(merchantId, currency, window);
            long exposure = store.exposure(merchantId, currency, window);

            RiskEvaluator.Context ctx = new RiskEvaluator.Context(
                    paymentId, merchantId, currency, amountMinor, normalizedCountry,
                    tier, policy, rules, velocity, exposure, windowStart, now);
            RiskEvaluator.Result result = RiskEvaluator.evaluate(ctx);

            RiskAssessment saved = store.insert(paymentId, merchantId, currency, amountMinor, normalizedCountry,
                    tier.tier(), policy == null ? null : policy.revision(), velocity, exposure, result);
            store.event(saved.id(), saved.status(), "EVALUATED", "risk-engine", result.reason());
            emitAssessmentEvent(saved, "risk." + saved.status().name().toLowerCase(Locale.ROOT),
                    "risk-engine", result.reason(), result.shadowHits());
            if (!result.shadowHits().isEmpty()) {
                emitAssessmentEvent(saved, "risk.shadow_hit", "risk-engine",
                        "Shadow rules matched: " + result.shadowHits(), result.shadowHits());
            }
            return saved;
        });
    }

    public RiskAssessment get(String merchant, UUID id) {
        return store.assessment(merchant, id, false).orElseThrow(RiskService::missing);
    }

    public RiskAssessment review(String merchant, UUID id, boolean approve, String reason, String actorId) {
        if (reason == null || reason.isBlank() || reason.length() > 500) {
            throw new DomainException("invalid_review_reason", "Review reason required", 400);
        }
        return tx.execute(t -> {
            RiskAssessment current = store.assessment(merchant, id, true).orElseThrow(RiskService::missing);
            RiskAssessment.Status next = current.review(approve);
            if (next == current.status()) return current;
            RiskAssessment updated = store.review(id, next, reason.strip());
            store.event(id, next, approve ? "APPROVED" : "REJECTED", actorId, reason.strip());
            emitAssessmentEvent(updated, "risk." + next.name().toLowerCase(Locale.ROOT), actorId, reason.strip(), List.of());
            return updated;
        });
    }

    public RiskAssessment assign(String merchant, UUID id, String assignee, String actorId) {
        if (assignee == null || assignee.isBlank() || assignee.length() > 120) {
            throw new DomainException("invalid_assignee", "Assignee identifier required", 400);
        }
        return tx.execute(t -> {
            RiskAssessment current = store.assessment(merchant, id, true).orElseThrow(RiskService::missing);
            RiskAssessment updated = store.assign(id, assignee.strip());
            store.event(id, current.status(), "ASSIGNED", actorId, "Assigned to " + assignee.strip());
            emitAssessmentEvent(updated, "risk.assigned", actorId, "Assigned to " + assignee.strip(), List.of());
            return updated;
        });
    }

    public RiskAssessment escalate(String merchant, UUID id, RiskAssessment.EscalationLevel level,
                                   String notes, String actorId) {
        if (level == null || notes == null || notes.isBlank() || notes.length() > 1000) {
            throw new DomainException("invalid_escalation", "Escalation level and notes required", 400);
        }
        return tx.execute(t -> {
            RiskAssessment current = store.assessment(merchant, id, true).orElseThrow(RiskService::missing);
            RiskAssessment updated = store.escalate(id, level, notes.strip());
            store.event(id, current.status(), "ESCALATED", actorId, level + ": " + truncate(notes.strip(), 450));
            emitAssessmentEvent(updated, "risk.escalated", actorId, level + ": " + truncate(notes.strip(), 450), List.of());
            return updated;
        });
    }

    public List<RiskAssessment> list(String merchant, RiskAssessment.Status status, int limit) {
        if (limit < 1 || limit > 200) throw new DomainException("invalid_limit", "Limit must be 1 through 200", 400);
        return store.list(merchant, status, limit);
    }

    public List<RiskStore.Event> history(String merchant, UUID id) {
        get(merchant, id);
        return store.events(id);
    }

    private void emitAssessmentEvent(RiskAssessment a, String eventType, String actorId, String reason, List<String> shadowHits) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("assessmentId", a.id().toString());
        data.put("paymentId", a.paymentId().toString());
        data.put("currency", a.currency());
        data.put("amountMinor", a.amountMinor());
        data.put("status", a.status().name());
        data.put("reason", reason);
        data.put("policyRevision", a.policyRevision());
        data.put("observedVelocity", a.observedVelocity());
        data.put("observedExposureMinor", a.observedExposureMinor());
        if (a.assignedTo() != null) data.put("assignee", a.assignedTo());
        if (shadowHits != null && !shadowHits.isEmpty()) data.put("shadowRulesTriggered", shadowHits);
        outbox.append(a.merchantId(), eventType, "RISK_ASSESSMENT", a.id().toString(), actorId, data);
    }

    private static int maxRuleWindow(List<RiskRule> rules, String currency) {
        return rules.stream()
                .filter(r -> r.enabled() && r.appliesToCurrency(currency) && r.windowSeconds() != null)
                .mapToInt(RiskRule::windowSeconds)
                .max()
                .orElse(DEFAULT_WINDOW_SECONDS);
    }

    private static int defaultAmountMultiplier(String tier) {
        return switch (tier) {
            case "GROWTH" -> 15_000;
            case "ENTERPRISE" -> 30_000;
            case "HIGH_RISK" -> 5_000;
            default -> 10_000;
        };
    }

    private static int defaultVelocityMultiplier(String tier) {
        return switch (tier) {
            case "GROWTH" -> 15_000;
            case "ENTERPRISE" -> 40_000;
            case "HIGH_RISK" -> 5_000;
            default -> 10_000;
        };
    }

    private static void validateCurrency(String currency) {
        try {
            if (currency == null || !currency.matches("[A-Z]{3}") || Currency.getInstance(currency).getDefaultFractionDigits() < 0) {
                throw new IllegalArgumentException();
            }
        } catch (RuntimeException e) {
            throw new DomainException("invalid_currency", "Valid currency required", 400);
        }
    }

    private static String truncate(String value, int max) {
        return value.length() > max ? value.substring(0, max) : value;
    }

    private static DomainException missing() {
        return new DomainException("risk_assessment_not_found", "Risk assessment not found", 404);
    }
}
