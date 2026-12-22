package io.meridian.settlement;

import io.meridian.settlement.domain.DomainException;
import io.meridian.settlement.ledger.OperationalLedger;
import io.meridian.settlement.settlement.SettlementService;
import io.meridian.settlement.settlement.SettlementStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigInteger;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@EnabledIfEnvironmentVariable(named = "SETTLEMENT_DATABASE_URL", matches = ".+")
class SettlementOperationsIntegrationTest {
    @Autowired SettlementService settlements;

    @Test
    void calculatesFeesAppliesRollingReserveAndReleasesReserve() {
        String merchant = "sit_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        settlements.saveFeeTier(merchant, "USD", 150, 50, 20, 0, "ops@meridian.test");
        settlements.saveReservePolicy(merchant, "USD", 1000, 0, true, "ops@meridian.test");

        UUID p1 = UUID.randomUUID();
        settlements.syncCapture(p1, merchant, "USD", 10_000, Instant.now());

        SettlementStore.SettlementBatch batch = settlements.runBatch(merchant, "batch-" + p1, "USD",
                "MANUAL", List.of(p1), "ops@meridian.test");
        assertEquals(10_000, batch.grossMinor());
        assertEquals(220, batch.totalFeeMinor()); // 150 + 50 + 20
        // 10% of (10_000 - 220 = 9_780) = 978
        assertEquals(978, batch.reserveMinor());
        assertEquals(8_802, batch.netAvailableMinor());

        OperationalLedger.ExtendedBalance before = settlements.extendedBalance(merchant, "USD");
        assertEquals(BigInteger.ZERO, before.pendingMinor());
        assertEquals(BigInteger.valueOf(8_802), before.availableMinor());
        assertEquals(BigInteger.valueOf(978), before.reservedMinor());

        List<SettlementStore.RollingReserve> released = settlements.releaseDueReserves(merchant);
        assertEquals(1, released.size());

        OperationalLedger.ExtendedBalance after = settlements.extendedBalance(merchant, "USD");
        assertEquals(BigInteger.valueOf(9_780), after.availableMinor());
        assertEquals(BigInteger.ZERO, after.reservedMinor());
    }

    @Test
    void preventsConcurrentHoldsFromOverdrawingAvailableBalance() throws Exception {
        String merchant = "sc_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        UUID p1 = UUID.randomUUID();
        settlements.syncCapture(p1, merchant, "USD", 1_000, Instant.now());
        settlements.runBatch(merchant, "b-" + p1, "USD", "MANUAL", List.of(p1), "ops");

        int threads = 4;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger succeeded = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        var pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = java.util.stream.IntStream.range(0, threads).mapToObj(i -> pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    settlements.placeHold(merchant, "USD", 600, "race-" + i, "ops");
                    succeeded.incrementAndGet();
                } catch (DomainException ex) {
                    if (ex.status() == 409) rejected.incrementAndGet();
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            })).collect(java.util.stream.Collectors.toList());
            ready.await();
            start.countDown();
            for (Future<?> f : futures) f.get();
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, succeeded.get());
        assertEquals(threads - 1, rejected.get());
        assertEquals(BigInteger.valueOf(400), settlements.extendedBalance(merchant, "USD").availableMinor());
        assertEquals(BigInteger.valueOf(600), settlements.extendedBalance(merchant, "USD").heldMinor());
    }
}
