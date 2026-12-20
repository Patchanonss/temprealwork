package io.meridian.financial.application;

import io.meridian.financial.domain.PaymentCommand;
import io.meridian.financial.persistence.FinancialStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

@Component
public class CommandRecovery {
    private static final Logger log = LoggerFactory.getLogger(CommandRecovery.class);
    private final FinancialStore store;
    private final PaymentService payments;
    private final TransactionTemplate transactions;
    private final int delaySeconds;

    public CommandRecovery(FinancialStore store, PaymentService payments, TransactionTemplate transactions,
                           @Value("${meridian.recovery-delay-seconds:30}") int delaySeconds) {
        if (delaySeconds < 1) throw new IllegalArgumentException("Recovery delay must be positive");
        this.store = store;
        this.payments = payments;
        this.transactions = transactions;
        this.delaySeconds = delaySeconds;
    }

    @Scheduled(fixedDelayString = "${meridian.recovery-poll-ms:5000}")
    public void retryPendingCommands() {
        List<PaymentCommand> claimed = transactions.execute(tx -> store.claimDueCommands(10, delaySeconds));
        if (claimed == null) return;
        for (PaymentCommand command : claimed) {
            try {
                payments.resume(command);
                log.info("Recovered command {}", command.id());
            } catch (RuntimeException error) {
                // The next attempt time was committed before the external call.
                log.warn("Command {} remains pending: {}", command.id(), error.getMessage());
            }
        }
    }
}
