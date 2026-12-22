package io.meridian.merchant;

import io.meridian.merchant.approval.ApprovalRequest;
import io.meridian.merchant.approval.ApprovalService;
import io.meridian.merchant.domain.DomainException;
import io.meridian.merchant.merchant.Merchant;
import io.meridian.merchant.merchant.MerchantService;
import io.meridian.merchant.operator.Operator;
import io.meridian.merchant.operator.OperatorPrincipal;
import io.meridian.merchant.operator.OperatorService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@EnabledIfEnvironmentVariable(named = "MERCHANT_DATABASE_URL", matches = ".+")
class MerchantManagementIntegrationTest {
    @Autowired OperatorService operators;
    @Autowired MerchantService merchants;
    @Autowired ApprovalService approvals;

    @Test
    void enforcesFourEyesApprovalAndKeyRotationGraceWindow() {
        String id = "it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        Operator adminA = operators.create("a_" + id + "@meridian.test", "Admin A", Operator.Role.OPS_ADMIN, "Pass#12345", "test");
        Operator adminB = operators.create("b_" + id + "@meridian.test", "Admin B", Operator.Role.OPS_ADMIN, "Pass#12345", "test");
        OperatorPrincipal pA = new OperatorPrincipal(adminA.email(), adminA.email(), adminA.role(), false, null);
        OperatorPrincipal pB = new OperatorPrincipal(adminB.email(), adminB.email(), adminB.role(), false, null);

        merchants.create(id, "Integration Corp", "US", Merchant.RiskTier.STANDARD, "12-3456789", false, pA);
        merchants.transition(id, Merchant.Action.SUBMIT, "ready", pA);
        ApprovalRequest req = approvals.request(id, ApprovalRequest.ActionType.MERCHANT_APPROVE,
                "MERCHANT", id, Map.of(), "approve me", pA);

        DomainException selfApprove = assertThrows(DomainException.class,
                () -> approvals.decide(req.id(), true, "self", pA));
        assertEquals("four_eyes_violation", selfApprove.code());

        ApprovalRequest approved = approvals.decide(req.id(), true, "peer reviewed", pB);
        assertEquals(ApprovalRequest.Status.APPROVED, approved.status());
        assertEquals(Merchant.Status.ACTIVE, merchants.get(id).status());

        MerchantService.IssuedKey first = merchants.issue(id, "primary", Merchant.Role.PAYMENTS, null, pA);
        MerchantService.RotatedKey rotated = merchants.rotateKey(id, first.id(), 300, pA);
        assertNotEquals(first.token(), rotated.newKey().token());
        assertEquals(Merchant.Role.PAYMENTS, merchants.authenticateKey(id, first.token()).role());
        assertEquals(Merchant.Role.PAYMENTS, merchants.authenticateKey(id, rotated.newKey().token()).role());
    }
}
