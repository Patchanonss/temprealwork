package io.meridian.settlement.pricing;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class FeeAndReserveCalculationTest {
    @Test
    void zeroFeeScheduleProducesZeroDeductions() {
        FeeEngine.FeeBreakdown empty = FeeEngine.calculate(25_000, 5, 0, List.of());
        assertEquals(0, empty.totalFeeMinor());
        assertEquals(0, empty.interchangeFeeMinor());
        assertEquals(0, empty.processingFeeMinor());
        assertEquals(0, empty.fixedFeeMinor());
    }

    @Test
    void preservesExactMinorUnitArithmeticOnLargeSettlements() {
        List<FeeEngine.FeeTier> tiers = List.of(
                new FeeEngine.FeeTier(UUID.randomUUID(), "m-big", "USD", 175, 45, 25, 0, "ops", null));
        long gross = 1_000_000_000L; // $10,000,000.00
        FeeEngine.FeeBreakdown breakdown = FeeEngine.calculate(gross, 100, 0, tiers);
        assertEquals(17_500_000L, breakdown.interchangeFeeMinor());
        assertEquals(4_500_000L, breakdown.processingFeeMinor());
        assertEquals(2_500L, breakdown.fixedFeeMinor());
        assertEquals(22_002_500L, breakdown.totalFeeMinor());
        assertTrue(breakdown.totalFeeMinor() < gross);
    }

    @Test
    void rollingReservePercentageNeverExceedsNetProceeds() {
        long netAfterFee = 9_780L;
        long reserve = FeeEngine.bps(netAfterFee, 1_000); // 10%
        assertEquals(978L, reserve);
        assertEquals(8_802L, netAfterFee - reserve);
    }
}
