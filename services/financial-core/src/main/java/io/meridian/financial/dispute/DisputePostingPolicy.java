package io.meridian.financial.dispute;

import io.meridian.financial.domain.JournalEntry;
import io.meridian.financial.movement.PostingPolicy;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static io.meridian.financial.domain.JournalEntry.Side.*;

public final class DisputePostingPolicy {
    private DisputePostingPolicy() {}

    public record Allocation(long pending,long available,long debt) {
        public static Allocation allocate(long amount,boolean settled,long spendable) {
            if (!settled) return new Allocation(amount,0,0);
            long funded=Math.min(amount,Math.max(0,spendable));
            return new Allocation(0,funded,amount-funded);
        }
    }

    public static JournalEntry chargeback(Dispute d) {
        List<JournalEntry.Posting> postings=new ArrayList<>();
        add(postings,PostingPolicy.pending(d.merchantId()),DEBIT,d.chargedPendingMinor());
        add(postings,PostingPolicy.available(d.merchantId()),DEBIT,d.chargedAvailableMinor());
        add(postings,PostingPolicy.disputeDebt(d.merchantId()),DEBIT,d.chargedDebtMinor());
        add(postings,d.chargedPendingMinor()>0?PostingPolicy.RECEIVABLE:PostingPolicy.CASH,CREDIT,d.amountMinor());
        return new JournalEntry(UUID.randomUUID(),d.paymentId(),d.currency(),postings);
    }

    public static JournalEntry reversal(Dispute d,boolean nowSettled,long outstandingDebt) {
        List<JournalEntry.Posting> postings=new ArrayList<>();
        if (!nowSettled) {
            add(postings,PostingPolicy.RECEIVABLE,DEBIT,d.amountMinor());
            add(postings,PostingPolicy.pending(d.merchantId()),CREDIT,d.amountMinor());
        } else {
            long debtCredit=Math.min(d.chargedDebtMinor(),Math.max(0,outstandingDebt));
            add(postings,PostingPolicy.CASH,DEBIT,d.amountMinor());
            add(postings,PostingPolicy.disputeDebt(d.merchantId()),CREDIT,debtCredit);
            add(postings,PostingPolicy.available(d.merchantId()),CREDIT,d.amountMinor()-debtCredit);
        }
        return new JournalEntry(UUID.randomUUID(),d.paymentId(),d.currency(),postings);
    }

    private static void add(List<JournalEntry.Posting> postings,String account,JournalEntry.Side side,long amount) {
        if (amount>0) postings.add(new JournalEntry.Posting(account,side,amount));
    }
}
