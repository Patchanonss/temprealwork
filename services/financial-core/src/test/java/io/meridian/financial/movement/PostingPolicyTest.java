package io.meridian.financial.movement;

import io.meridian.financial.domain.JournalEntry.Posting;
import io.meridian.financial.domain.JournalEntry.Side;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class PostingPolicyTest {
    private Movement movement(Movement.Type type, long amount, long fee) {
        return new Movement(UUID.randomUUID(), "m", type, Movement.Status.PENDING, UUID.randomUUID(),
                null, "USD", amount, fee, "APPROVE", Instant.EPOCH);
    }

    @Test
    void refundUsesCorrectFundingAccount() {
        Movement refund = movement(Movement.Type.REFUND, 200, 0);
        assertEquals(List.of(new Posting("MERCHANT_PAYABLE:m", Side.DEBIT, 200),
                new Posting("PROCESSOR_RECEIVABLE", Side.CREDIT, 200)),
                PostingPolicy.refund(refund, PostingPolicy.pending("m")).postings());
        assertEquals(List.of(new Posting("MERCHANT_AVAILABLE:m", Side.DEBIT, 200),
                new Posting("CASH_AT_BANK", Side.CREDIT, 200)),
                PostingPolicy.refund(refund, PostingPolicy.available("m")).postings());
    }

    @Test
    void settlementSplitsFeeAndPayoutReducesAvailableFunds() {
        assertEquals(List.of(new Posting("CASH_AT_BANK", Side.DEBIT, 1000),
                new Posting("PROCESSOR_RECEIVABLE", Side.CREDIT, 1000),
                new Posting("MERCHANT_PAYABLE:m", Side.DEBIT, 1000),
                new Posting("MERCHANT_AVAILABLE:m", Side.CREDIT, 950),
                new Posting("PLATFORM_FEE_REVENUE", Side.CREDIT, 50)),
                PostingPolicy.settlement(movement(Movement.Type.SETTLEMENT, 1000, 50)).postings());
        assertEquals(List.of(new Posting("MERCHANT_AVAILABLE:m", Side.DEBIT, 300),
                new Posting("CASH_AT_BANK", Side.CREDIT, 300)),
                PostingPolicy.payout(movement(Movement.Type.PAYOUT, 300, 0)).postings());
    }

    @Test
    void settlementRejectsOverflow() {
        assertThrows(ArithmeticException.class,
                () -> PostingPolicy.settlement(movement(Movement.Type.SETTLEMENT, Long.MAX_VALUE, 0)));
    }
}
