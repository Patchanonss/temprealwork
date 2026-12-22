package io.meridian.risk.risk;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class RiskEvaluatorTest {
    @Test
    void evaluatesPolicyTierRulesShadowAndExplainability() {
        RiskPolicy base = new RiskPolicy("m-1", "USD", 10_000, 5_000, 5, 3600, 20_000L, 3);
        RiskEvaluator.TierConfig highRisk = new RiskEvaluator.TierConfig("HIGH_RISK", 5_000, 5_000);
        RiskRule shadowCountry = new RiskRule(UUID.randomUUID(), "m-1", "shadow-country",
                RiskRule.RuleType.COUNTRY_DENYLIST, null, null, null, null,
                List.of("US"), RiskRule.Action.BLOCK, true, 10, true, Instant.now(), Instant.now());

        RiskEvaluator.Result result = RiskEvaluator.evaluate(new RiskEvaluator.Context(
                UUID.randomUUID(), "m-1", "USD", 3_000, "US", highRisk, base,
                List.of(shadowCountry), 1, 8_000, Instant.now().minusSeconds(3600), Instant.now()));

        // HIGH_RISK 0.5x scales review from 5_000 to 2_500 and exposure from 20_000 to 10_000.
        // Shadow rule matches US without escalating to BLOCK.
        assertEquals(RiskAssessment.Status.REVIEW, result.status());
        assertEquals(List.of("shadow-country"), result.shadowHits());
        assertEquals("HIGH_RISK", result.explanation().get("merchantTier"));
        assertEquals(11_000L, result.explanation().get("projectedExposureMinor"));
    }

    @Test
    void blocksOnActiveDenylistRule() {
        RiskRule denylist = new RiskRule(UUID.randomUUID(), "m-1", "deny-ru",
                RiskRule.RuleType.COUNTRY_DENYLIST, null, null, null, null,
                List.of("XX"), RiskRule.Action.BLOCK, false, 1, true, Instant.now(), Instant.now());
        RiskEvaluator.Result result = RiskEvaluator.evaluate(new RiskEvaluator.Context(
                UUID.randomUUID(), "m-1", "USD", 100, "XX", RiskEvaluator.TierConfig.standard(),
                null, List.of(denylist), 0, 0, null, Instant.now()));
        assertEquals(RiskAssessment.Status.BLOCK, result.status());
        assertTrue(result.shadowHits().isEmpty());
    }
}
