package io.meridian.financial.risk;

import io.meridian.financial.domain.DomainException;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class RiskPolicyTest {
    @Test void thresholdsAndVelocity() {
        RiskPolicy p = new RiskPolicy("merchant","USD",1000,500,3,60,1);
        assertEquals(RiskAssessment.Status.ALLOW,p.evaluate(499,2).status());
        assertEquals("AMOUNT_REVIEW",p.evaluate(500,0).reason());
        assertEquals("VELOCITY_REVIEW",p.evaluate(499,3).reason());
        assertEquals(RiskAssessment.Status.BLOCK,p.evaluate(1001,0).status());
        assertThrows(DomainException.class,()->new RiskPolicy("m","USD",100,101,1,1,1));
    }
    @Test void reviewTransitions() {
        RiskAssessment a = new RiskAssessment(UUID.randomUUID(),UUID.randomUUID(),"m","USD",500,1,0,
                RiskAssessment.Status.REVIEW,"AMOUNT_REVIEW",null,Instant.EPOCH,null);
        assertFalse(a.permitted());
        assertEquals(RiskAssessment.Status.APPROVED,a.review(true));
        RiskAssessment blocked = new RiskAssessment(a.id(),a.paymentId(),"m","USD",500,1,0,
                RiskAssessment.Status.BLOCK,"AMOUNT_LIMIT",null,Instant.EPOCH,null);
        assertEquals(403,blocked.denied().status());
        assertThrows(DomainException.class,()->blocked.review(true));
    }
}
