package io.meridian.financial.domain;

import io.meridian.financial.routing.ProviderRoute;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static io.meridian.financial.domain.Payment.*;
import static org.junit.jupiter.api.Assertions.*;

class PaymentPhase9Test {

    @Test
    void multiCaptureTransitionsAndEnforcesRemainingAuthorization() {
        Payment created = new Payment(UUID.randomUUID(), "m1", 1000, "USD", "APPROVE",
                Status.CREATED, 0, 0, 0, null, CaptureMode.MULTIPLE, false);
        Payment auth = created.apply(Operation.AUTHORIZE, 1000, Outcome.APPROVED, false, Instant.now().plusSeconds(3600));
        assertEquals(Status.AUTHORIZED, auth.status());
        assertEquals(1000, auth.remainingCapturableMinor());

        long c1 = auth.validate(Operation.CAPTURE, 400L);
        Payment p1 = auth.apply(Operation.CAPTURE, c1, Outcome.APPROVED, false, auth.authExpiresAt());
        assertEquals(Status.PARTIALLY_CAPTURED, p1.status());
        assertEquals(400, p1.capturedMinor());
        assertEquals(600, p1.remainingCapturableMinor());

        // Over-capture beyond remaining fails
        assertThrows(DomainException.class, () -> p1.validate(Operation.CAPTURE, 601L));

        // Second partial capture with finalCapture=true closes capture window
        long c2 = p1.validate(Operation.CAPTURE, 300L);
        Payment p2 = p1.apply(Operation.CAPTURE, c2, Outcome.APPROVED, true, p1.authExpiresAt());
        assertEquals(Status.CAPTURED, p2.status());
        assertEquals(700, p2.capturedMinor());
        assertEquals(0, p2.remainingCapturableMinor());
        assertThrows(DomainException.class, () -> p2.validate(Operation.CAPTURE, 100L));
    }

    @Test
    void authorizationExpiryAndReversalLifecycle() {
        Instant past = Instant.now().minusSeconds(10);
        Payment auth = new Payment(UUID.randomUUID(), "m1", 500, "EUR", "APPROVE",
                Status.AUTHORIZED, 500, 0, 0, past, CaptureMode.SINGLE, false);
        assertTrue(auth.isAuthorizationExpired(Instant.now()));
        assertEquals(0, auth.validate(Operation.EXPIRE, null));
        Payment expired = auth.apply(Operation.EXPIRE, 0, Outcome.APPROVED);
        assertEquals(Status.EXPIRED, expired.status());
        DomainException ex = assertThrows(DomainException.class, () -> expired.validate(Operation.CAPTURE, 100L));
        assertEquals("authorization_expired", ex.code());

        // Reversal of captured payment produces balanced compensating journal
        Payment captured = new Payment(UUID.randomUUID(), "m1", 800, "USD", "APPROVE",
                Status.CAPTURED, 800, 800, 0, null, CaptureMode.SINGLE, false);
        long reverseAmt = captured.validate(Operation.REVERSE, null);
        assertEquals(800, reverseAmt);
        Payment reversed = captured.apply(Operation.REVERSE, reverseAmt, Outcome.APPROVED);
        assertEquals(Status.REVERSED, reversed.status());
        assertEquals(800, reversed.reversedMinor());

        JournalEntry entry = JournalEntry.reversal(reversed, reverseAmt);
        assertEquals(2, entry.postings().size());
        assertEquals(JournalEntry.Side.DEBIT, entry.postings().get(0).side());
        assertEquals("MERCHANT_PAYABLE:m1", entry.postings().get(0).account());
        assertEquals(JournalEntry.Side.CREDIT, entry.postings().get(1).side());
        assertEquals("PROCESSOR_RECEIVABLE", entry.postings().get(1).account());
    }

    @Test
    void scaChallengeTransitionsAndWalletProviderSupport() {
        Payment created = new Payment(UUID.randomUUID(), "m1", 1200, "THB", "SCA_CHALLENGE",
                Status.CREATED, 0, 0, 0, null, CaptureMode.SINGLE, true);
        Payment pendingSca = created.requireAction();
        assertEquals(Status.REQUIRES_ACTION, pendingSca.status());
        assertEquals(1200, pendingSca.validate(Operation.AUTHORIZE, null));
        Payment declined = pendingSca.declineSca();
        assertEquals(Status.DECLINED, declined.status());

        assertTrue(ProviderRoute.Provider.WALLET_SIMULATOR.supports("USD"));
        assertTrue(ProviderRoute.Provider.WALLET_SIMULATOR.supports("THB"));
        assertTrue(ProviderRoute.Provider.WALLET_SIMULATOR.supports("AUD"));
        assertFalse(ProviderRoute.Provider.WALLET_SIMULATOR.supports("ZZZ"));
    }

    @Test
    void authExpiresAtTruncatesSubMicrosecondNanosToMatchPostgresTimestamptz() {
        Instant nanos = Instant.parse("2026-12-29T16:15:40.123456789Z");
        Payment created = new Payment(UUID.randomUUID(), "m1", 1000, "USD", "APPROVE",
                Status.CREATED, 0, 0, 0, nanos, CaptureMode.SINGLE, false);
        assertEquals(Instant.parse("2026-12-29T16:15:40.123456Z"), created.authExpiresAt());

        Payment authorized = created.apply(Operation.AUTHORIZE, 1000, Outcome.APPROVED, false, nanos);
        assertEquals(Instant.parse("2026-12-29T16:15:40.123456Z"), authorized.authExpiresAt());
    }
}
