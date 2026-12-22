package io.meridian.financial.domain;

import java.util.List;
import java.util.UUID;

public record JournalEntry(UUID id, UUID paymentId, String currency, List<Posting> postings) {
    public enum Side { DEBIT, CREDIT }
    public record Posting(String account, Side side, long amountMinor) {
        public Posting {
            if (account == null || account.isBlank() || side == null || amountMinor <= 0) {
                throw new IllegalArgumentException("Invalid posting");
            }
        }
    }

    public JournalEntry {
        postings = List.copyOf(postings);
        long debits = 0;
        long credits = 0;
        for (Posting posting : postings) {
            if (posting.side() == Side.DEBIT) debits = Math.addExact(debits, posting.amountMinor());
            else credits = Math.addExact(credits, posting.amountMinor());
        }
        if (debits == 0 || debits != credits) {
            throw new IllegalArgumentException("Journal must balance within its currency");
        }
    }

    public static JournalEntry capture(Payment payment) {
        return capture(payment, payment.capturedMinor());
    }

    public static JournalEntry capture(Payment payment, long amountMinor) {
        return new JournalEntry(UUID.randomUUID(), payment.id(), payment.currency(), List.of(
                new Posting("PROCESSOR_RECEIVABLE", Side.DEBIT, amountMinor),
                new Posting("MERCHANT_PAYABLE:" + payment.merchantId(), Side.CREDIT, amountMinor)));
    }

    public static JournalEntry reversal(Payment payment, long amountMinor) {
        return new JournalEntry(UUID.randomUUID(), payment.id(), payment.currency(), List.of(
                new Posting("MERCHANT_PAYABLE:" + payment.merchantId(), Side.DEBIT, amountMinor),
                new Posting("PROCESSOR_RECEIVABLE", Side.CREDIT, amountMinor)));
    }
}
