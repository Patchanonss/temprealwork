package io.meridian.settlement.pricing;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class FeeEngineTest {
    @Test
    void selectsVolumeTierAndRoundsHalfUpInMinorUnits() {
        List<FeeEngine.FeeTier> tiers = List.of(
                new FeeEngine.FeeTier(UUID.randomUUID(), "m1", "USD", 150, 50, 30, 0, "ops", null),
                new FeeEngine.FeeTier(UUID.randomUUID(), "m1", "USD", 100, 25, 15, 100_000, "ops", null));

        FeeEngine.FeeBreakdown standard = FeeEngine.calculate(10_000, 2, 10_000, tiers);
        assertEquals(0, standard.appliedThresholdMinor());
        assertEquals(150, standard.interchangeFeeMinor());
        assertEquals(50, standard.processingFeeMinor());
        assertEquals(60, standard.fixedFeeMinor());
        assertEquals(260, standard.totalFeeMinor());

        FeeEngine.FeeBreakdown discounted = FeeEngine.calculate(10_000, 2, 150_000, tiers);
        assertEquals(100_000, discounted.appliedThresholdMinor());
        assertEquals(100, discounted.interchangeFeeMinor());
        assertEquals(25, discounted.processingFeeMinor());
        assertEquals(30, discounted.fixedFeeMinor());
        assertEquals(155, discounted.totalFeeMinor());
    }

    @Test
    void capsFeesAtGrossAmount() {
        List<FeeEngine.FeeTier> tiers = List.of(
                new FeeEngine.FeeTier(UUID.randomUUID(), "m1", "USD", 500, 500, 500, 0, "ops", null));
        FeeEngine.FeeBreakdown breakdown = FeeEngine.calculate(100, 1, 0, tiers);
        assertEquals(100, breakdown.totalFeeMinor());
        assertEquals(100, breakdown.interchangeFeeMinor() + breakdown.processingFeeMinor() + breakdown.fixedFeeMinor());
    }

    @Test
    void bpsUsesExactHalfUpRounding() {
        assertEquals(1, FeeEngine.bps(100, 50)); // 0.5 -> 1
        assertEquals(10, FeeEngine.bps(1000, 100)); // 1%
        assertEquals(100, FeeEngine.bps(1000, 1000)); // 10%
    }
}
