package io.meridian.financial.movement;

import io.meridian.financial.domain.JournalEntry;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static io.meridian.financial.domain.JournalEntry.Side.CREDIT;
import static io.meridian.financial.domain.JournalEntry.Side.DEBIT;

public final class PostingPolicy {
    public static final String RECEIVABLE = "PROCESSOR_RECEIVABLE";
    public static final String CASH = "CASH_AT_BANK";
    public static final String FEE_REVENUE = "PLATFORM_FEE_REVENUE";

    private PostingPolicy() {}

    public static String pending(String merchant) { return "MERCHANT_PAYABLE:" + merchant; }
    public static String available(String merchant) { return "MERCHANT_AVAILABLE:" + merchant; }
    public static String disputeDebt(String merchant) { return "MERCHANT_DISPUTE_RECEIVABLE:" + merchant; }

    public static JournalEntry refund(Movement m, String liability) {
        return new JournalEntry(UUID.randomUUID(), m.paymentId(), m.currency(), List.of(
                new JournalEntry.Posting(liability, DEBIT, m.amountMinor()),
                new JournalEntry.Posting(liability.equals(pending(m.merchantId())) ? RECEIVABLE : CASH, CREDIT, m.amountMinor())));
    }

    public static JournalEntry payout(Movement m) {
        return new JournalEntry(UUID.randomUUID(), null, m.currency(), List.of(
                new JournalEntry.Posting(available(m.merchantId()), DEBIT, m.amountMinor()),
                new JournalEntry.Posting(CASH, CREDIT, m.amountMinor())));
    }

    public static JournalEntry settlement(Movement m) { return settlement(m,0); }

    public static JournalEntry settlement(Movement m,long debtRecovery) {
        List<JournalEntry.Posting> postings = new ArrayList<>();
        postings.add(new JournalEntry.Posting(CASH, DEBIT, m.amountMinor()));
        postings.add(new JournalEntry.Posting(RECEIVABLE, CREDIT, m.amountMinor()));
        postings.add(new JournalEntry.Posting(pending(m.merchantId()), DEBIT, m.amountMinor()));
        long net = m.amountMinor() - m.feeMinor();
        if (debtRecovery<0 || debtRecovery>net) throw new IllegalArgumentException("Invalid debt recovery");
        if (debtRecovery>0) postings.add(new JournalEntry.Posting(disputeDebt(m.merchantId()), CREDIT, debtRecovery));
        net-=debtRecovery;
        if (net > 0) postings.add(new JournalEntry.Posting(available(m.merchantId()), CREDIT, net));
        if (m.feeMinor() > 0) postings.add(new JournalEntry.Posting(FEE_REVENUE, CREDIT, m.feeMinor()));
        return new JournalEntry(UUID.randomUUID(), null, m.currency(), postings);
    }
}
