package io.meridian.merchant.merchant;

import io.meridian.merchant.domain.DomainException;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class MerchantTest {
    private static Merchant merchant(Merchant.Status status) {
        Instant now = Instant.now();
        return new Merchant("m-1", "Acme Corp", "US", status, Merchant.RiskTier.STANDARD, "12-3456789", null, now, now);
    }

    @Test
    void supportsValidLifecycleTransitions() {
        assertEquals(Merchant.Status.SUBMITTED, merchant(Merchant.Status.DRAFT).transition(Merchant.Action.SUBMIT));
        assertEquals(Merchant.Status.ACTIVE, merchant(Merchant.Status.SUBMITTED).transition(Merchant.Action.APPROVE));
        assertEquals(Merchant.Status.REJECTED, merchant(Merchant.Status.SUBMITTED).transition(Merchant.Action.REJECT));
        assertEquals(Merchant.Status.SUSPENDED, merchant(Merchant.Status.ACTIVE).transition(Merchant.Action.SUSPEND));
        assertEquals(Merchant.Status.ACTIVE, merchant(Merchant.Status.SUSPENDED).transition(Merchant.Action.RESUME));
    }

    @Test
    void rejectsInvalidTransition() {
        DomainException error = assertThrows(DomainException.class,
                () -> merchant(Merchant.Status.DRAFT).transition(Merchant.Action.APPROVE));
        assertEquals(409, error.status());
    }

    @Test
    void defaultScopesRespectRole() {
        assertTrue(Merchant.defaultScopes(Merchant.Role.ADMIN).contains("payouts:write"));
        assertFalse(Merchant.defaultScopes(Merchant.Role.PAYMENTS).contains("payouts:write"));
        assertTrue(Merchant.defaultScopes(Merchant.Role.READ_ONLY).stream().noneMatch(s -> s.endsWith(":write")));
    }
}
