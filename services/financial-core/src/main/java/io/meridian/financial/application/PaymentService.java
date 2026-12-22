package io.meridian.financial.application;

import io.meridian.financial.domain.*;
import io.meridian.financial.integration.MerchantClient;
import io.meridian.financial.integration.RiskClient;
import io.meridian.financial.integration.SettlementClient;
import io.meridian.financial.persistence.FinancialStore;
import io.meridian.financial.provider.ProviderClient;
import io.meridian.financial.routing.RoutingStore;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Currency;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
public class PaymentService {
    private static final Set<String> SCENARIOS = Set.of("APPROVE", "DECLINE", "TIMEOUT_ONCE", "DUPLICATE_CALLBACK");
    private final FinancialStore store;
    private final TransactionTemplate transactions;
    private final ProviderClient provider;
    private final RiskClient risk;
    private final MerchantClient merchants;
    private final SettlementClient settlements;
    private final RoutingStore routing;
    private record AuthorizationAttempt(PaymentCommand command, RiskClient.Decision denied) {}

    public PaymentService(FinancialStore store, TransactionTemplate transactions, ProviderClient provider,
                          RiskClient risk, MerchantClient merchants, SettlementClient settlements, RoutingStore routing) {
        this.store = store;
        this.transactions = transactions;
        this.provider = provider;
        this.risk = risk;
        this.merchants = merchants;
        this.settlements = settlements;
        this.routing = routing;
    }

    public Payment create(String merchant, String key, long amount, String currency, String scenario) {
        validateIdentity(merchant, key);
        if (amount <= 0 || currency == null || !currency.matches("[A-Z]{3}")) {
            throw new DomainException("invalid_payment", "Positive minor-unit amount and uppercase currency required", 400);
        }
        try {
            if (Currency.getInstance(currency).getDefaultFractionDigits() < 0) throw new IllegalArgumentException();
        } catch (IllegalArgumentException e) {
            throw new DomainException("invalid_currency", "Unknown or unsupported currency", 400);
        }
        String selectedScenario = scenario == null ? "APPROVE" : scenario;
        if (!SCENARIOS.contains(selectedScenario)) {
            throw new DomainException("invalid_scenario", "Unknown simulation scenario", 400);
        }
        String fingerprint = "CREATE:" + amount + ":" + currency + ":" + selectedScenario;
        return transactions.execute(tx -> {
            store.lockKey(merchant, key);
            if (store.movementKeyExists(merchant,key)) {
                throw new DomainException("idempotency_conflict", "Idempotency key already used for a different request", 409);
            }
            var existing = store.command(merchant, key);
            if (existing.isPresent()) return replay(existing.get(), fingerprint).result();
            Payment payment = new Payment(UUID.randomUUID(), merchant, amount, currency, selectedScenario,
                    Payment.Status.CREATED, 0, 0);
            store.insert(payment);
            routing.assign(payment);
            PaymentCommand command = pending(merchant, key, payment.id(), Payment.Operation.CREATE, fingerprint, amount);
            store.insert(command);
            store.complete(command, payment, Payment.Outcome.APPROVED);
            store.event(command, payment, "payment.created");
            return payment;
        });
    }

    public List<Payment> list(String merchant,Payment.Status status,int limit) {
        if (limit<1 || limit>200) throw new DomainException("invalid_limit","Limit must be 1 through 200",400);
        return store.payments(merchant,status,limit);
    }

    public Payment get(String merchant, UUID id) {
        return owned(merchant, id, false);
    }

    public List<JournalEntry> journal(String merchant, UUID id) {
        owned(merchant, id, false);
        return store.journal(id);
    }

    public Payment execute(String merchant, String key, UUID id, Payment.Operation operation, Long amount) {
        validateIdentity(merchant, key);
        String fingerprint = operation.name() + ":" + id + ":" + amount;
        AuthorizationAttempt attempt = transactions.execute(tx -> {
            store.lockKey(merchant, key);
            if (store.movementKeyExists(merchant,key)) {
                throw new DomainException("idempotency_conflict", "Idempotency key already used for a different request", 409);
            }
            var existing = store.command(merchant, key);
            if (existing.isPresent()) return new AuthorizationAttempt(replay(existing.get(), fingerprint),null);
            Payment payment = owned(merchant, id, true);
            if (store.hasPending(id)) {
                throw new DomainException("command_in_progress", "Another financial command is pending", 409);
            }
            long commandAmount = payment.validate(operation, amount);
            if (operation == Payment.Operation.AUTHORIZE) {
                String country = merchants.find(payment.merchantId()).map(m -> m.country()).orElse(null);
                RiskClient.Decision decision = risk.evaluate(payment, country);
                if (!decision.permitted()) return new AuthorizationAttempt(null, decision);
            }
            PaymentCommand c = pending(merchant, key, id, operation, fingerprint, commandAmount);
            store.insert(c);
            return new AuthorizationAttempt(c,null);
        });
        if (attempt.denied()!=null) throw attempt.denied().denied();
        return resume(attempt.command());
    }

    public Payment resume(PaymentCommand command) {
        // Callback delivery or another caller may have completed a previously claimed command.
        PaymentCommand latest = store.command(command.id()).orElseThrow();
        if (latest.completed()) return latest.result();
        Payment current = owned(command.merchantId(), command.paymentId(), false);
        UUID id = command.paymentId();
        Payment.Operation operation = command.operation();
        // A created payment has no provider-side authorization to cancel.
        if (operation == Payment.Operation.CANCEL && current.authorizedMinor() == 0) {
            return complete(new ProviderClient.Result(command.id(), id, operation, 0, current.currency(), Payment.Outcome.APPROVED));
        }
        return complete(provider.execute(command, current));
    }

    public Payment complete(ProviderClient.Result result) {
        if (result == null || result.commandId() == null || result.outcome() == null) {
            throw new DomainException("invalid_provider_result", "Provider result is incomplete", 400);
        }
        Payment completed = transactions.execute(tx -> {
            PaymentCommand reference = store.command(result.commandId()).orElseThrow(() ->
                    new DomainException("command_not_found", "Unknown provider command", 404));
            Payment payment = owned(reference.merchantId(), reference.paymentId(), true);
            PaymentCommand command = store.command(reference.id()).orElseThrow();
            if (!payment.id().equals(result.paymentId()) || command.operation() != result.operation()
                    || command.amountMinor() != result.amountMinor() || !payment.currency().equals(result.currency())
                    || command.operation() == Payment.Operation.CREATE) {
                throw new DomainException("provider_result_mismatch", "Provider result does not match command", 409);
            }
            if (command.completed()) {
                if (command.outcome() != result.outcome()) {
                    throw new DomainException("provider_result_mismatch", "Conflicting provider outcome", 409);
                }
                return command.result();
            }
            Payment updated = payment.apply(command.operation(), command.amountMinor(), result.outcome());
            store.update(updated);
            if (command.operation() == Payment.Operation.CAPTURE && result.outcome() == Payment.Outcome.APPROVED) {
                store.journal(JournalEntry.capture(updated), command.id());
            }
            store.complete(command, updated, result.outcome());
            store.event(command, updated, eventType(command.operation(), result.outcome()));
            return updated;
        });
        if (result.operation() == Payment.Operation.CAPTURE && result.outcome() == Payment.Outcome.APPROVED) {
            settlements.syncCapture(completed);
        }
        return completed;
    }

    private String eventType(Payment.Operation operation, Payment.Outcome outcome) {
        if (outcome == Payment.Outcome.DECLINED) return "payment." + operation.name().toLowerCase(java.util.Locale.ROOT) + "_declined";
        return switch (operation) {
            case AUTHORIZE -> "payment.authorized";
            case CAPTURE -> "payment.captured";
            case CANCEL -> "payment.canceled";
            case CREATE -> "payment.created";
        };
    }

    private Payment owned(String merchant, UUID id, boolean lock) {
        return store.payment(merchant, id, lock).orElseThrow(() ->
                new DomainException("payment_not_found", "Payment not found", 404));
    }

    private PaymentCommand replay(PaymentCommand command, String fingerprint) {
        if (!command.fingerprint().equals(fingerprint)) {
            throw new DomainException("idempotency_conflict", "Idempotency key already used for a different request", 409);
        }
        return command;
    }

    private PaymentCommand pending(String merchant, String key, UUID id, Payment.Operation operation, String fingerprint, long amount) {
        return new PaymentCommand(UUID.randomUUID(), merchant, key, id, operation, fingerprint, amount, "PENDING", null, null);
    }

    private void validateIdentity(String merchant, String key) {
        if (merchant == null || !merchant.matches("[A-Za-z0-9_-]{1,100}")
                || key == null || key.isBlank() || key.length() > 200) {
            throw new DomainException("invalid_request", "Valid merchant and Idempotency-Key are required", 400);
        }
    }
}
