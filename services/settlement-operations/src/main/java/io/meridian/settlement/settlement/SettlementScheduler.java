package io.meridian.settlement.settlement;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class SettlementScheduler {
    private final SettlementService settlements;
    private final boolean enabled;

    public SettlementScheduler(SettlementService settlements,
                               @Value("${meridian.schedulers-enabled:true}") boolean enabled) {
        this.settlements = settlements;
        this.enabled = enabled;
    }

    @Scheduled(fixedDelayString = "${meridian.reserve-release-poll-ms:5000}")
    public void releaseMaturedReserves() {
        if (!enabled) return;
        settlements.releaseDueReserves(null);
    }

    @Scheduled(fixedDelayString = "${meridian.batch-schedule-poll-ms:10000}")
    public void executeScheduledBatches() {
        if (!enabled) return;
        settlements.runDueSchedules();
    }
}
