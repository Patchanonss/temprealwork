package io.meridian.financial.merchant;

import io.meridian.financial.domain.DomainException;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import static org.junit.jupiter.api.Assertions.*;

class MerchantTest {
    private Merchant merchant(Merchant.Status status) {
        return new Merchant("m", "Merchant", "US", status, Instant.EPOCH, Instant.EPOCH);
    }

    @Test
    void onboardingAndSuspensionTransitions() {
        assertEquals(Merchant.Status.SUBMITTED, merchant(Merchant.Status.DRAFT).transition(Merchant.Action.SUBMIT));
        assertEquals(Merchant.Status.ACTIVE, merchant(Merchant.Status.SUBMITTED).transition(Merchant.Action.APPROVE));
        assertEquals(Merchant.Status.REJECTED, merchant(Merchant.Status.SUBMITTED).transition(Merchant.Action.REJECT));
        assertEquals(Merchant.Status.SUSPENDED, merchant(Merchant.Status.ACTIVE).transition(Merchant.Action.SUSPEND));
        assertEquals(Merchant.Status.ACTIVE, merchant(Merchant.Status.SUSPENDED).transition(Merchant.Action.RESUME));
    }

    @Test
    void invalidTransitionsAreRejected() {
        assertThrows(DomainException.class, () -> merchant(Merchant.Status.DRAFT).transition(Merchant.Action.APPROVE));
        assertThrows(DomainException.class, () -> merchant(Merchant.Status.REJECTED).transition(Merchant.Action.RESUME));
        assertThrows(DomainException.class, () -> merchant(Merchant.Status.ACTIVE).transition(Merchant.Action.SUBMIT));
    }
}
