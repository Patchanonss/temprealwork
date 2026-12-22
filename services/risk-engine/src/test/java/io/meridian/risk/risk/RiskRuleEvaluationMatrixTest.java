package io.meridian.risk.risk;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class RiskRuleEvaluationMatrixTest {
    @Test
    void allowsNormalPaymentWithinPolicyAndNoMatchingRules() {
        RiskPolicy policy = new RiskPolicy("m-ok", "USD", 100_000, 50_000, 20, 3600, 500_000L, 1);
        RiskEvaluator.Result res = RiskEvaluator.evaluate(new RiskEvaluator.Context(
                UUID.randomUUID(), "m-ok", "USD", 2_500, "US",
                RiskEvaluator.TierConfig.standard(), policy, List.of(),
                2, 5_000, Instant.now().minusSeconds(600), Instant.now()));
        assertEquals(RiskAssessment.Status.ALLOW, res.status());
        assertTrue(res.shadowHits().isEmpty());
    }

    @Test
    void blocksWhenVelocityExceedsLimit() {
        RiskPolicy policy = new RiskPolicy("m-vel", "USD", 100_000, 50_000, 3, 3600, 500_000L, 1);
        RiskEvaluator.Result res = RiskEvaluator.evaluate(new RiskEvaluator.Context(
                UUID.randomUUID(), "m-vel", "USD", 1_000, "US",
                RiskEvaluator.TierConfig.standard(), policy, List.of(),
                5, 5_000, Instant.now().minusSeconds(60), Instant.now()));
        assertNotEquals(RiskAssessment.Status.ALLOW, res.status());
    }

    @Test
    void disabledRuleDoesNotTriggerBlock() {
        RiskRule disabled = new RiskRule(UUID.randomUUID(), "m-dis", "disabled-deny",
                RiskRule.RuleType.COUNTRY_DENYLIST, null, null, null, null,
                List.of("US"), RiskRule.Action.BLOCK, false, 1, false, Instant.now(), Instant.now());
        RiskEvaluator.Result res = RiskEvaluator.evaluate(new RiskEvaluator.Context(
                UUID.randomUUID(), "m-dis", "USD", 500, "US",
                RiskEvaluator.TierConfig.standard(), null, List.of(disabled),
                0, 0, null, Instant.now()));
        assertEquals(RiskAssessment.Status.ALLOW, res.status());
    }
}
