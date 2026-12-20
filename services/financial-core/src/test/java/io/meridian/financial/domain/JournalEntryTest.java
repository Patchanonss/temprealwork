package io.meridian.financial.domain;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static io.meridian.financial.domain.JournalEntry.*;

class JournalEntryTest {
    @Test
    void capturePostsBalancedAmountForMerchant() {
        Payment payment = new Payment(UUID.randomUUID(), "merchant", 1000, "USD", "APPROVE", Payment.Status.CAPTURED, 1000, 600);
        JournalEntry entry = JournalEntry.capture(payment);
        assertEquals(payment.id(), entry.paymentId());
        assertEquals("USD", entry.currency());
        assertEquals(List.of(new Posting("PROCESSOR_RECEIVABLE", Side.DEBIT, 600),
                new Posting("MERCHANT_PAYABLE:merchant", Side.CREDIT, 600)), entry.postings());
    }

    @Test
    void rejectsInvalidAndUnbalancedPostings() {
        assertThrows(IllegalArgumentException.class, () -> new Posting("", Side.DEBIT, 1));
        assertThrows(IllegalArgumentException.class, () -> new Posting("account", Side.CREDIT, 0));
        assertThrows(IllegalArgumentException.class, () -> new JournalEntry(UUID.randomUUID(), UUID.randomUUID(), "USD", List.of()));
        assertThrows(IllegalArgumentException.class, () -> new JournalEntry(UUID.randomUUID(), UUID.randomUUID(), "USD", List.of(
                new Posting("a", Side.DEBIT, 10), new Posting("b", Side.CREDIT, 9))));
    }

    @Test
    void rejectsOverflowInPostingTotals() {
        assertThrows(ArithmeticException.class, () -> new JournalEntry(UUID.randomUUID(), UUID.randomUUID(), "USD", List.of(
                new Posting("a", Side.DEBIT, Long.MAX_VALUE), new Posting("b", Side.DEBIT, 1),
                new Posting("c", Side.CREDIT, Long.MAX_VALUE))));
    }
}
