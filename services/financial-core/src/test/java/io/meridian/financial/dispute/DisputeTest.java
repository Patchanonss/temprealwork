package io.meridian.financial.dispute;

import io.meridian.financial.domain.DomainException;
import io.meridian.financial.domain.JournalEntry;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class DisputeTest {
    private Dispute dispute(Dispute.Status status,long pending,long available,long debt) {
        return new Dispute(UUID.randomUUID(),"m",UUID.randomUUID(),"provider","USD",500,"fraud",
                Instant.parse("2026-01-02T00:00:00Z"),status,pending,available,debt,null,Instant.EPOCH,Instant.EPOCH);
    }
    @Test void deadlineAndResolution() {
        Dispute open=dispute(Dispute.Status.OPEN,500,0,0);
        Instant before=Instant.parse("2026-01-01T00:00:00Z");
        assertThrows(DomainException.class,()->open.resolve(Dispute.Outcome.LOST,before,false));
        assertEquals(Dispute.Status.LOST,open.resolve(Dispute.Outcome.LOST,before,true));
        assertThrows(DomainException.class,()->open.requireOpen(open.deadline()));
        assertEquals(Dispute.Status.WON,dispute(Dispute.Status.EVIDENCE_SUBMITTED,500,0,0).resolve(Dispute.Outcome.WON,before,false));
    }
    @Test void accountingUsesFundingAndRestoresRecoveredDebt() {
        assertEquals(new DisputePostingPolicy.Allocation(500,0,0),DisputePostingPolicy.Allocation.allocate(500,false,100));
        assertEquals(new DisputePostingPolicy.Allocation(0,200,300),DisputePostingPolicy.Allocation.allocate(500,true,200));
        Dispute settled=dispute(Dispute.Status.OPEN,0,200,300);
        JournalEntry chargeback=DisputePostingPolicy.chargeback(settled);
        assertTrue(chargeback.postings().contains(new JournalEntry.Posting("MERCHANT_DISPUTE_RECEIVABLE:m",JournalEntry.Side.DEBIT,300)));
        JournalEntry reversal=DisputePostingPolicy.reversal(settled,true,100);
        assertTrue(reversal.postings().contains(new JournalEntry.Posting("MERCHANT_DISPUTE_RECEIVABLE:m",JournalEntry.Side.CREDIT,100)));
        assertTrue(reversal.postings().contains(new JournalEntry.Posting("MERCHANT_AVAILABLE:m",JournalEntry.Side.CREDIT,400)));
        assertTrue(DisputePostingPolicy.reversal(dispute(Dispute.Status.OPEN,500,0,0),false,0).postings()
                .contains(new JournalEntry.Posting("MERCHANT_PAYABLE:m",JournalEntry.Side.CREDIT,500)));
    }
}
