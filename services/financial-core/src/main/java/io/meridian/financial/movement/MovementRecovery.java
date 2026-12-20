package io.meridian.financial.movement;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

@Component
public class MovementRecovery {
    private static final Logger log=LoggerFactory.getLogger(MovementRecovery.class);
    private final MovementStore store;
    private final MovementService movements;
    private final TransactionTemplate tx;

    public MovementRecovery(MovementStore store,MovementService movements,TransactionTemplate tx) {
        this.store=store;
        this.movements=movements;
        this.tx=tx;
    }

    @Scheduled(fixedDelayString="${meridian.recovery-poll-ms:5000}")
    public void recover() {
        List<MovementStore.Stored> due=tx.execute(t->store.claimDue(10));
        if (due==null) return;
        for (var command:due) {
            try {
                movements.resume(command);
                log.info("Recovered movement {}",command.movement().id());
            } catch (RuntimeException failure) {
                log.warn("Movement {} remains pending: {}",command.movement().id(),failure.getMessage());
            }
        }
    }
}
