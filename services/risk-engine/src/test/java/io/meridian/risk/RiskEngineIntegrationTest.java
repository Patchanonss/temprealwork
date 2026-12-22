package io.meridian.risk;

import io.meridian.risk.risk.RiskAssessment;
import io.meridian.risk.risk.RiskRule;
import io.meridian.risk.risk.RiskService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@EnabledIfEnvironmentVariable(named = "RISK_DATABASE_URL", matches = ".+")
class RiskEngineIntegrationTest {
    @Autowired RiskService risk;

    @Test
    void persistsExplainableAssessmentsAssignmentAndEscalation() {
        String merchant = "rit_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        risk.configure(merchant, "USD", 50_000, 10_000, 5, 3600, 40_000L, "ops@meridian.test");
        risk.saveRule(new RiskRule(UUID.randomUUID(), merchant, "shadow-big",
                RiskRule.RuleType.AMOUNT_LIMIT, "USD", 5_000L, null, null, List.of(),
                RiskRule.Action.BLOCK, true, 10, true, null, null), "ops@meridian.test");

        RiskAssessment assessed = risk.evaluate(UUID.randomUUID(), merchant, "USD", 12_000, "US");
        assertEquals(RiskAssessment.Status.REVIEW, assessed.status());
        assertEquals(List.of("shadow-big"), assessed.explanation().get("shadowRulesTriggered"));

        RiskAssessment assigned = risk.assign(merchant, assessed.id(), "analyst@meridian.test", "ops@meridian.test");
        assertEquals("analyst@meridian.test", assigned.assignedTo());

        RiskAssessment escalated = risk.escalate(merchant, assessed.id(),
                RiskAssessment.EscalationLevel.ELEVATED, "Needs senior review", "analyst@meridian.test");
        assertEquals(RiskAssessment.EscalationLevel.ELEVATED, escalated.escalationLevel());
        assertTrue(risk.history(merchant, assessed.id()).size() >= 3);
    }
}
