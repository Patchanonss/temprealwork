package io.meridian.financial.application;

import io.meridian.financial.domain.*;
import io.meridian.financial.integration.MerchantClient;
import io.meridian.financial.integration.RiskClient;
import io.meridian.financial.integration.SettlementClient;
import io.meridian.financial.persistence.FinancialStore;
import io.meridian.financial.provider.ProviderClient;
import io.meridian.financial.routing.ProviderRoute;
import io.meridian.financial.routing.RoutingStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;

@Service
public class PaymentService {
    private static final Set<String> SCENARIOS = Set.of("APPROVE", "DECLINE", "TIMEOUT_ONCE", "DUPLICATE_CALLBACK", "SCA_CHALLENGE");

    public record PaymentPage(List<Payment> items, String nextCursor, boolean hasMore) {}

    private final FinancialStore store;
    private final TransactionTemplate transactions;
    private final ProviderClient provider;
    private final RiskClient risk;
    private final MerchantClient merchants;
    private final SettlementClient settlements;
    private final RoutingStore routing;
    private final long defaultAuthExpirySeconds;

    private record AuthorizationAttempt(PaymentCommand command, RiskClient.Decision denied, Payment immediateResult) {}

    public PaymentService(FinancialStore store, TransactionTemplate transactions, ProviderClient provider,
                          RiskClient risk, MerchantClient merchants, SettlementClient settlements, RoutingStore routing,
                          @Value("${meridian.auth-expiry-seconds:604800}") long defaultAuthExpirySeconds) {
        this.store = store;
        this.transactions = transactions;
        this.provider = provider;
        this.risk = risk;
        this.merchants = merchants;
        this.settlements = settlements;
        this.routing = routing;
        this.defaultAuthExpirySeconds = defaultAuthExpirySeconds;
    }

    public Payment create(String merchant, String key, long amount, String currency, String scenario) {
        return create(merchant, key, amount, currency, scenario, Payment.CaptureMode.SINGLE, false, null);
    }

    public Payment create(String merchant, String key, long amount, String currency, String scenario,
                          Payment.CaptureMode captureMode, boolean scaRequired, Long authExpiresInSeconds) {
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
        Payment.CaptureMode mode = captureMode == null ? Payment.CaptureMode.SINGLE : captureMode;
        boolean requireSca = scaRequired || "SCA_CHALLENGE".equals(selectedScenario);
        if (authExpiresInSeconds != null && (authExpiresInSeconds < 1 || authExpiresInSeconds > 30L * 86400)) {
            throw new DomainException("invalid_auth_expiry", "Authorization expiry must be between 1 and 2592000 seconds", 400);
        }
        Instant requestedExpiry = authExpiresInSeconds == null ? null : Instant.now().plusSeconds(authExpiresInSeconds);
        String fingerprint = "CREATE:" + amount + ":" + currency + ":" + selectedScenario
                + (mode == Payment.CaptureMode.SINGLE && !requireSca && authExpiresInSeconds == null
                ? "" : ":" + mode + ":" + requireSca + ":" + authExpiresInSeconds);
        return transactions.execute(tx -> {
            store.lockKey(merchant, key);
            if (store.movementKeyExists(merchant, key)) {
                throw new DomainException("idempotency_conflict", "Idempotency key already used for a different request", 409);
            }
            var existing = store.command(merchant, key);
            if (existing.isPresent()) return replay(existing.get(), fingerprint).result();
            Payment payment = new Payment(UUID.randomUUID(), merchant, amount, currency, selectedScenario,
                    Payment.Status.CREATED, 0, 0, 0, requestedExpiry, mode, requireSca);
            store.insert(payment);
            routing.assign(payment);
            PaymentCommand command = pending(merchant, key, payment.id(), Payment.Operation.CREATE, fingerprint, amount);
            store.insert(command);
            store.complete(command, payment, Payment.Outcome.APPROVED);
            store.event(command, payment, "payment.created");
            return payment;
        });
    }

    public List<Payment> list(String merchant, Payment.Status status, int limit) {
        return listPage(merchant, status, null, null, null, limit).items();
    }

    public PaymentPage listPage(String merchant, Payment.Status status, Instant from, Instant to, String cursor, int limit) {
        if (limit < 1 || limit > 200) {
            throw new DomainException("invalid_limit", "Limit must be 1 through 200", 400);
        }
        if (from != null && to != null && !from.isBefore(to)) {
            throw new DomainException("invalid_time_range", "'from' must be strictly before 'to'", 400);
        }
        FinancialStore.PaymentCursor decoded = decodeCursor(cursor);
        List<FinancialStore.PaymentRow> rows = store.paymentsPage(merchant, status, from, to, decoded, limit + 1);
        boolean hasMore = rows.size() > limit;
        List<FinancialStore.PaymentRow> pageRows = hasMore ? rows.subList(0, limit) : rows;
        String nextCursor = hasMore ? encodeCursor(pageRows.get(pageRows.size() - 1)) : null;
        return new PaymentPage(pageRows.stream().map(FinancialStore.PaymentRow::payment).toList(), nextCursor, hasMore);
    }

    public Payment get(String merchant, UUID id) {
        return owned(merchant, id, false);
    }

    public List<JournalEntry> journal(String merchant, UUID id) {
        owned(merchant, id, false);
        return store.journal(id);
    }

    public List<FinancialStore.CaptureRecord> captures(String merchant, UUID id) {
        owned(merchant, id, false);
        return store.captures(id);
    }

    public Optional<FinancialStore.ScaChallenge> scaChallenge(String merchant, UUID id) {
        owned(merchant, id, false);
        return store.latestScaChallenge(id);
    }

    public Payment execute(String merchant, String key, UUID id, Payment.Operation operation, Long amount) {
        return execute(merchant, key, id, operation, amount, false);
    }

    public Payment execute(String merchant, String key, UUID id, Payment.Operation operation, Long amount, boolean finalCapture) {
        validateIdentity(merchant, key);
        String fingerprint = operation.name() + ":" + id + ":" + amount + (finalCapture ? ":FINAL" : "");
        AuthorizationAttempt attempt = transactions.execute(tx -> {
            store.lockKey(merchant, key);
            if (store.movementKeyExists(merchant, key)) {
                throw new DomainException("idempotency_conflict", "Idempotency key already used for a different request", 409);
            }
            var existing = store.command(merchant, key);
            if (existing.isPresent()) {
                return new AuthorizationAttempt(replay(existing.get(), fingerprint), null, null);
            }
            Payment payment = owned(merchant, id, true);
            if (store.hasPending(id)) {
                throw new DomainException("command_in_progress", "Another financial command is pending", 409);
            }
            if (operation == Payment.Operation.CAPTURE && payment.isAuthorizationExpired(Instant.now())) {
                throw new DomainException("authorization_expired", "Authorization has expired", 409);
            }
            long commandAmount = payment.validate(operation, amount);
            if (operation == Payment.Operation.AUTHORIZE) {
                String country = merchants.find(payment.merchantId()).map(m -> m.country()).orElse(null);
                RiskClient.Decision decision = risk.evaluate(payment, country);
                if (!decision.permitted()) return new AuthorizationAttempt(null, decision, null);
                if (payment.scaRequired() && payment.status() == Payment.Status.CREATED) {
                    Payment challenged = payment.requireAction();
                    store.update(challenged);
                    store.createScaChallenge(payment.id(), merchant, "3DS_CHALLENGE");
                    PaymentCommand c = pending(merchant, key, id, operation, fingerprint, commandAmount);
                    store.insert(c);
                    store.complete(c, challenged, Payment.Outcome.APPROVED);
                    store.event(c, challenged, "payment.sca_required");
                    return new AuthorizationAttempt(c, null, challenged);
                }
            }
            PaymentCommand c = pending(merchant, key, id, operation, fingerprint, commandAmount);
            store.insert(c);
            return new AuthorizationAttempt(c, null, null);
        });
        if (attempt.denied() != null) throw attempt.denied().denied();
        if (attempt.immediateResult() != null) return attempt.immediateResult();
        return resume(attempt.command());
    }

    public Payment completeSca(String merchant, String key, UUID id, String outcome) {
        validateIdentity(merchant, key);
        if (!"APPROVED".equals(outcome) && !"FAILED".equals(outcome)) {
            throw new DomainException("invalid_sca_outcome", "SCA outcome must be APPROVED or FAILED", 400);
        }
        String fingerprint = "SCA_COMPLETE:" + id + ":" + outcome;
        AuthorizationAttempt attempt = transactions.execute(tx -> {
            store.lockKey(merchant, key);
            if (store.movementKeyExists(merchant, key)) {
                throw new DomainException("idempotency_conflict", "Idempotency key already used for a different request", 409);
            }
            var existing = store.command(merchant, key);
            if (existing.isPresent()) {
                return new AuthorizationAttempt(replay(existing.get(), fingerprint), null, null);
            }
            Payment payment = owned(merchant, id, true);
            if (payment.status() != Payment.Status.REQUIRES_ACTION) {
                throw new DomainException("invalid_payment_state", "Payment does not require SCA action", 409);
            }
            if (store.hasPending(id)) {
                throw new DomainException("command_in_progress", "Another financial command is pending", 409);
            }
            store.completeScaChallenge(id, outcome);
            if ("FAILED".equals(outcome)) {
                Payment declined = payment.declineSca();
                store.update(declined);
                PaymentCommand c = pending(merchant, key, id, Payment.Operation.AUTHORIZE, fingerprint, payment.amountMinor());
                store.insert(c);
                store.complete(c, declined, Payment.Outcome.DECLINED);
                store.event(c, declined, "payment.sca_failed");
                return new AuthorizationAttempt(c, null, declined);
            }
            PaymentCommand c = pending(merchant, key, id, Payment.Operation.AUTHORIZE, fingerprint, payment.amountMinor());
            store.insert(c);
            return new AuthorizationAttempt(c, null, null);
        });
        if (attempt.immediateResult() != null) return attempt.immediateResult();
        return resume(attempt.command());
    }

    public List<Payment> expireStale(int limit) {
        int capped = Math.max(1, Math.min(limit, 200));
        List<Payment> expired = new ArrayList<>();
        for (Payment candidate : store.findExpiredAuthorized(capped)) {
            try {
                Payment result = execute(candidate.merchantId(), "expire:" + candidate.id(),
                        candidate.id(), Payment.Operation.EXPIRE, null);
                if (result.status() == Payment.Status.EXPIRED) {
                    expired.add(result);
                }
            } catch (DomainException ignored) {
                // Concurrent capture or cancellation won the race; safe to skip.
            }
        }
        return expired;
    }

    @Scheduled(fixedDelayString = "${meridian.auth-expiry-sweep-ms:60000}")
    public void scheduledExpireStale() {
        try {
            expireStale(50);
        } catch (RuntimeException ignored) {
            // Keep scheduler resilient during startup or transient DB disconnects.
        }
    }

    public Payment resume(PaymentCommand command) {
        // Callback delivery or another caller may have completed a previously claimed command.
        PaymentCommand latest = store.command(command.id()).orElseThrow();
        if (latest.completed()) return latest.result();
        Payment current = owned(command.merchantId(), command.paymentId(), false);
        UUID id = command.paymentId();
        Payment.Operation operation = command.operation();
        // A created or pending-SCA payment has no provider-side authorization to cancel.
        if (operation == Payment.Operation.CANCEL && current.authorizedMinor() == 0) {
            return complete(new ProviderClient.Result(command.id(), id, operation, 0, current.currency(), Payment.Outcome.APPROVED));
        }
        Payment providerPayment = "SCA_CHALLENGE".equals(current.scenario())
                ? new Payment(current.id(), current.merchantId(), current.amountMinor(), current.currency(),
                "APPROVE", current.status(), current.authorizedMinor(), current.capturedMinor(),
                current.reversedMinor(), current.authExpiresAt(), current.captureMode(), current.scaRequired())
                : current;

        ProviderRoute.Provider assigned = routing.provider(id);
        try {
            return complete(provider.execute(command, providerPayment, assigned));
        } catch (DomainException e) {
            if (operation == Payment.Operation.AUTHORIZE && "provider_unavailable".equals(e.code())) {
                Optional<ProviderRoute.Provider> fallback = routing.fallbackFor(current, assigned);
                if (fallback.isPresent()) {
                    routing.reassignOnFailover(current, assigned, fallback.get());
                    return complete(provider.execute(command, providerPayment, fallback.get()));
                }
            }
            throw e;
        }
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
            boolean finalCapture = command.fingerprint().endsWith(":FINAL");
            Instant nextExpiry = payment.authExpiresAt();
            if (command.operation() == Payment.Operation.AUTHORIZE && result.outcome() == Payment.Outcome.APPROVED && nextExpiry == null) {
                nextExpiry = Instant.now().plusSeconds(defaultAuthExpirySeconds);
            }
            Payment updated = payment.apply(command.operation(), command.amountMinor(), result.outcome(), finalCapture, nextExpiry);
            store.update(updated);
            if (command.operation() == Payment.Operation.CAPTURE && result.outcome() == Payment.Outcome.APPROVED) {
                store.journal(JournalEntry.capture(updated, command.amountMinor()), command.id());
                store.insertCapture(updated.id(), command.id(), updated.merchantId(), command.amountMinor(),
                        updated.currency(), finalCapture || updated.status() == Payment.Status.CAPTURED);
            } else if (command.operation() == Payment.Operation.REVERSE && result.outcome() == Payment.Outcome.APPROVED
                    && command.amountMinor() > 0) {
                store.journal(JournalEntry.reversal(updated, command.amountMinor()), command.id());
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
        if (outcome == Payment.Outcome.DECLINED) {
            return "payment." + operation.name().toLowerCase(Locale.ROOT) + "_declined";
        }
        return switch (operation) {
            case AUTHORIZE -> "payment.authorized";
            case CAPTURE -> "payment.captured";
            case CANCEL -> "payment.canceled";
            case REVERSE -> "payment.reversed";
            case EXPIRE -> "payment.expired";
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

    private static String encodeCursor(FinancialStore.PaymentRow row) {
        String raw = row.createdAt().toString() + "|" + row.payment().id();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private static FinancialStore.PaymentCursor decodeCursor(String token) {
        if (token == null || token.isBlank()) return null;
        try {
            if (token.length() > 200) throw new IllegalArgumentException();
            String[] parts = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8).split("\\|", -1);
            if (parts.length != 2) throw new IllegalArgumentException();
            return new FinancialStore.PaymentCursor(Instant.parse(parts[0]), UUID.fromString(parts[1]));
        } catch (RuntimeException e) {
            throw new DomainException("invalid_cursor", "Invalid payment cursor", 400);
        }
    }
}
