package io.meridian.merchant.operator;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.EnumSet;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class OperatorRbacPolicyTest {
    @Test
    void definesDistinctOperatorRolesAndActiveFlag() {
        EnumSet<Operator.Role> roles = EnumSet.allOf(Operator.Role.class);
        assertEquals(5, roles.size());
        assertTrue(roles.contains(Operator.Role.OPS_ADMIN));
        assertTrue(roles.contains(Operator.Role.OPS_RISK));
        assertTrue(roles.contains(Operator.Role.OPS_FINANCE));
        assertTrue(roles.contains(Operator.Role.OPS_SUPPORT));
        assertTrue(roles.contains(Operator.Role.OPS_READ_ONLY));

        Instant now = Instant.now();
        Operator op = new Operator(
                UUID.randomUUID(), "analyst@meridian.test", "Risk Analyst",
                Operator.Role.OPS_RISK, true, now, now);
        assertTrue(op.active());
        assertEquals(Operator.Role.OPS_RISK, op.role());
    }

    @Test
    void operatorPrincipalPreservesRoleAndLegacySecretFlag() {
        OperatorPrincipal secretPrincipal = new OperatorPrincipal(
                "ops-secret", "ops-secret", Operator.Role.OPS_ADMIN, true, null);
        OperatorPrincipal sessionPrincipal = new OperatorPrincipal(
                "op-1", "finance@meridian.test", Operator.Role.OPS_FINANCE, false, UUID.randomUUID());

        assertTrue(secretPrincipal.legacySecret());
        assertFalse(sessionPrincipal.legacySecret());
        assertEquals(Operator.Role.OPS_FINANCE, sessionPrincipal.role());
        assertNotNull(sessionPrincipal.sessionId());
    }
}
