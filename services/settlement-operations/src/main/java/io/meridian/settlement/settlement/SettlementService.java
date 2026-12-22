package io.meridian.settlement.settlement;

import io.meridian.settlement.domain.DomainException;
import io.meridian.settlement.ledger.OperationalLedger;
import io.meridian.settlement.outbox.OutboxStore;
import io.meridian.settlement.pricing.FeeEngine;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigInteger;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
public class SettlementService {
    public record RefundAllocation(UUID paymentId, String merchantId, String currency, long capturedMinor,
                                   long alreadyRefundedMinor, long netRefundableMinor, boolean settled,
                                   long fromPendingMinor, long fromAvailableMinor, long fromReservedMinor) {}

    private final SettlementStore store;
    private final OperationalLedger ledger;
    private final OutboxStore outbox;
    private final TransactionTemplate tx;

    public SettlementService(SettlementStore store, OperationalLedger ledger, OutboxStore outbox, TransactionTemplate tx) {
        this.store = store;
        this.ledger = ledger;
        this.outbox = outbox;
        this.tx = tx;
    }

    public boolean syncCapture(UUID paymentId, String merchantId, String currency, long capturedMinor, Instant capturedAt) {
        validateCurrency(currency);
        if (paymentId == null || merchantId == null || merchantId.isBlank() || capturedMinor <= 0) {
            throw new DomainException("invalid_capture", "Valid paymentId, merchantId, currency and capturedMinor required", 400);
        }
        Instant ts = capturedAt == null ? Instant.now() : capturedAt;
        return Boolean.TRUE.equals(tx.execute(t -> {
            ledger.lockFunds(merchantId, currency);
            boolean inserted = store.insertCapture(paymentId, merchantId, currency, capturedMinor, ts);
            if (!inserted) return false;
            ledger.post(merchantId, "CAPTURE", paymentId.toString(), currency,
                    "Capture projection synced for payment " + paymentId,
                    List.of(
                            new OperationalLedger.Posting(OperationalLedger.RECEIVABLE, OperationalLedger.Side.DEBIT, capturedMinor),
                            new OperationalLedger.Posting(OperationalLedger.pending(merchantId), OperationalLedger.Side.CREDIT, capturedMinor)));
            return true;
        }));
    }

    public List<FeeEngine.FeeTier> feeSchedule(String merchantId, String currency) {
        validateCurrency(currency);
        return store.feeTiers(merchantId, currency);
    }

    public FeeEngine.FeeTier saveFeeTier(String merchantId, String currency, int interchangeBps, int processingBps,
                                         long fixedFeeMinor, long monthlyVolumeThresholdMinor, String actorId) {
        validateCurrency(currency);
        FeeEngine.FeeTier tier = new FeeEngine.FeeTier(UUID.randomUUID(), merchantId, currency,
                interchangeBps, processingBps, fixedFeeMinor, monthlyVolumeThresholdMinor, actorId, null);
        return store.saveFeeTier(tier);
    }

    public FeeEngine.FeeBreakdown previewFees(String merchantId, String currency, long grossMinor, int paymentCount) {
        validateCurrency(currency);
        long volume = store.monthlyVolume(merchantId, currency);
        return FeeEngine.calculate(grossMinor, paymentCount, volume, store.feeTiers(merchantId, currency));
    }

    public SettlementStore.ReservePolicy saveReservePolicy(String merchantId, String currency, int reserveBps,
                                                           int holdDays, boolean enabled, String actorId) {
        validateCurrency(currency);
        if (reserveBps < 0 || reserveBps > 10_000 || holdDays < 0 || holdDays > 365) {
            throw new DomainException("invalid_reserve_policy", "reserveBps must be 0..10000 and holdDays 0..365", 400);
        }
        return store.saveReservePolicy(merchantId, currency, reserveBps, holdDays, enabled, actorId);
    }

    public SettlementStore.ReservePolicy reservePolicy(String merchantId, String currency) {
        validateCurrency(currency);
        return store.reservePolicy(merchantId, currency)
                .orElseThrow(() -> new DomainException("reserve_policy_not_found", "Reserve policy not found", 404));
    }

    public SettlementStore.SettlementSchedule saveSchedule(String merchantId, String currency, int cutoffMinutes,
                                                             long minBatchMinor, boolean enabled, String actorId) {
        validateCurrency(currency);
        if (cutoffMinutes < 1 || cutoffMinutes > 1440 || minBatchMinor <= 0) {
            throw new DomainException("invalid_schedule", "cutoffMinutes must be 1..1440 and minBatchMinor > 0", 400);
        }
        return store.saveSchedule(merchantId, currency, cutoffMinutes, minBatchMinor, enabled, actorId);
    }

    public SettlementStore.SettlementSchedule schedule(String merchantId, String currency) {
        validateCurrency(currency);
        return store.schedule(merchantId, currency)
                .orElseThrow(() -> new DomainException("schedule_not_found", "Settlement schedule not found", 404));
    }

    public SettlementStore.SettlementBatch runBatch(String merchantId, String key, String currency,
                                                      String triggerType, List<UUID> requestedIds, String actorId) {
        validateCurrency(currency);
        if (key == null || key.isBlank() || key.length() > 200) {
            throw new DomainException("invalid_idempotency_key", "Idempotency-Key required", 400);
        }
        return tx.execute(t -> {
            ledger.lockFunds(merchantId, currency);
            var existing = store.batchByKey(merchantId, key);
            if (existing.isPresent()) return existing.get();

            List<SettlementStore.CapturedPayment> candidates;
            if (requestedIds != null && !requestedIds.isEmpty()) {
                candidates = new ArrayList<>();
                for (UUID id : requestedIds.stream().distinct().sorted().toList()) {
                    SettlementStore.CapturedPayment cp = store.findCapture(merchantId, id, true)
                            .orElseThrow(() -> new DomainException("capture_not_found", "Capture not found: " + id, 404));
                    if (!cp.currency().equals(currency) || cp.settledBatchId() != null) {
                        throw new DomainException("settlement_ineligible", "Capture ineligible for settlement: " + id, 409);
                    }
                    candidates.add(cp);
                }
            } else {
                candidates = store.eligibleCaptures(merchantId, currency, 500);
            }
            if (candidates.isEmpty()) {
                throw new DomainException("no_eligible_captures", "No unsettled captures found", 409);
            }

            long gross = 0;
            for (var c : candidates) {
                gross = Math.addExact(gross, c.capturedMinor() - c.refundedMinor());
            }
            long monthlyVol = store.monthlyVolume(merchantId, currency);
            FeeEngine.FeeBreakdown fee = FeeEngine.calculate(gross, candidates.size(), monthlyVol,
                    store.feeTiers(merchantId, currency));
            long afterFees = gross - fee.totalFeeMinor();
            long debtRecovery = ledger.balance(merchantId, currency).outstandingDisputeDebtMinor()
                    .min(BigInteger.valueOf(afterFees)).longValueExact();
            long remaining = afterFees - debtRecovery;

            Optional<SettlementStore.ReservePolicy> reservePolicy = store.reservePolicy(merchantId, currency)
                    .filter(p -> p.enabled() && p.reserveBps() > 0);
            long reserveMinor = reservePolicy.map(p -> Math.min(remaining, FeeEngine.bps(afterFees, p.reserveBps()))).orElse(0L);
            long netAvailable = remaining - reserveMinor;

            UUID batchId = UUID.randomUUID();
            List<OperationalLedger.Posting> postings = new ArrayList<>();
            postings.add(new OperationalLedger.Posting(OperationalLedger.CASH, OperationalLedger.Side.DEBIT, gross));
            postings.add(new OperationalLedger.Posting(OperationalLedger.RECEIVABLE, OperationalLedger.Side.CREDIT, gross));
            postings.add(new OperationalLedger.Posting(OperationalLedger.pending(merchantId), OperationalLedger.Side.DEBIT, gross));
            if (fee.interchangeFeeMinor() > 0) {
                postings.add(new OperationalLedger.Posting(OperationalLedger.INTERCHANGE_REVENUE,
                        OperationalLedger.Side.CREDIT, fee.interchangeFeeMinor()));
            }
            long processingAndFixed = fee.processingFeeMinor() + fee.fixedFeeMinor();
            if (processingAndFixed > 0) {
                postings.add(new OperationalLedger.Posting(OperationalLedger.PROCESSING_REVENUE,
                        OperationalLedger.Side.CREDIT, processingAndFixed));
            }
            if (debtRecovery > 0) {
                postings.add(new OperationalLedger.Posting(OperationalLedger.disputeDebt(merchantId),
                        OperationalLedger.Side.CREDIT, debtRecovery));
            }
            if (reserveMinor > 0) {
                postings.add(new OperationalLedger.Posting(OperationalLedger.reserved(merchantId),
                        OperationalLedger.Side.CREDIT, reserveMinor));
            }
            if (netAvailable > 0) {
                postings.add(new OperationalLedger.Posting(OperationalLedger.available(merchantId),
                        OperationalLedger.Side.CREDIT, netAvailable));
            }

            UUID journalId = ledger.post(merchantId, "SETTLEMENT", batchId.toString(), currency,
                    "Settlement batch (" + triggerType + ") for " + candidates.size() + " captures", postings);
            SettlementStore.SettlementBatch batch = store.insertBatch(batchId, merchantId, key, currency,
                    triggerType, candidates.size(), gross, fee, reserveMinor, debtRecovery, netAvailable, journalId, actorId);
            for (var c : candidates) {
                long netItem = c.capturedMinor() - c.refundedMinor();
                store.insertBatchItem(batchId, c.paymentId(), netItem);
                store.markCaptureSettled(c.paymentId(), batchId);
            }
            if (reserveMinor > 0) {
                int holdDays = reservePolicy.get().holdDays();
                Instant releaseAt = Instant.now().plus(holdDays, ChronoUnit.DAYS);
                store.insertReserve(batchId, merchantId, currency, reserveMinor, holdDays, releaseAt, journalId);
            }
            outbox.append(merchantId, "settlement.batch_completed", "SETTLEMENT", batchId.toString(), currency, Map.of(
                    "amountMinor", gross,
                    "feeMinor", fee.totalFeeMinor(),
                    "reserveMinor", reserveMinor,
                    "status", "COMPLETED"));
            return batch;
        });
    }

    public List<SettlementStore.RollingReserve> releaseDueReserves(String merchantId) {
        return tx.execute(t -> {
            List<SettlementStore.RollingReserve> due = store.dueReserves(merchantId, 100);
            List<SettlementStore.RollingReserve> released = new ArrayList<>();
            for (var r : due) {
                ledger.lockFunds(r.merchantId(), r.currency());
                UUID journalId = ledger.post(r.merchantId(), "RESERVE_RELEASE", r.id().toString(), r.currency(),
                        "Rolling reserve released after " + r.holdDays() + " days",
                        List.of(
                                new OperationalLedger.Posting(OperationalLedger.reserved(r.merchantId()),
                                        OperationalLedger.Side.DEBIT, r.amountMinor()),
                                new OperationalLedger.Posting(OperationalLedger.available(r.merchantId()),
                                        OperationalLedger.Side.CREDIT, r.amountMinor())));
                SettlementStore.RollingReserve done = store.markReserveReleased(r.id(), journalId);
                released.add(done);
                outbox.append(r.merchantId(), "reserve.released", "RESERVE", r.id().toString(), r.currency(), Map.of(
                        "reserveMinor", r.amountMinor(),
                        "status", "RELEASED"));
            }
            return released;
        });
    }

    public SettlementStore.ManualHold placeHold(String merchantId, String currency, long amountMinor,
                                                String reason, String actorId) {
        validateCurrency(currency);
        if (amountMinor <= 0 || reason == null || reason.isBlank() || reason.length() > 500) {
            throw new DomainException("invalid_hold", "Positive amountMinor and reason required", 400);
        }
        return tx.execute(t -> {
            ledger.lockFunds(merchantId, currency);
            ledger.balance(merchantId, currency).requireAvailable(amountMinor);
            UUID journalId = ledger.post(merchantId, "MANUAL_HOLD", merchantId, currency,
                    "Manual ops hold: " + reason.strip(),
                    List.of(
                            new OperationalLedger.Posting(OperationalLedger.available(merchantId),
                                    OperationalLedger.Side.DEBIT, amountMinor),
                            new OperationalLedger.Posting(OperationalLedger.held(merchantId),
                                    OperationalLedger.Side.CREDIT, amountMinor)));
            SettlementStore.ManualHold hold = store.insertHold(merchantId, currency, amountMinor, reason.strip(), actorId, journalId);
            outbox.append(merchantId, "settlement.hold_placed", "RESERVE", hold.id().toString(), currency, Map.of(
                    "amountMinor", amountMinor, "status", "ACTIVE", "reason", reason.strip()));
            return hold;
        });
    }

    public SettlementStore.ManualHold releaseHold(String merchantId, UUID holdId, String reason, String actorId) {
        if (reason == null || reason.isBlank() || reason.length() > 500) {
            throw new DomainException("invalid_reason", "Release reason required", 400);
        }
        return tx.execute(t -> {
            SettlementStore.ManualHold current = store.findHold(merchantId, holdId, true)
                    .orElseThrow(() -> new DomainException("hold_not_found", "Manual hold not found", 404));
            if (!"ACTIVE".equals(current.status())) {
                throw new DomainException("hold_already_released", "Hold is not active", 409);
            }
            ledger.lockFunds(merchantId, current.currency());
            UUID journalId = ledger.post(merchantId, "MANUAL_HOLD_RELEASE", holdId.toString(), current.currency(),
                    "Manual hold released: " + reason.strip(),
                    List.of(
                            new OperationalLedger.Posting(OperationalLedger.held(merchantId),
                                    OperationalLedger.Side.DEBIT, current.amountMinor()),
                            new OperationalLedger.Posting(OperationalLedger.available(merchantId),
                                    OperationalLedger.Side.CREDIT, current.amountMinor())));
            SettlementStore.ManualHold released = store.releaseHold(holdId, actorId, reason.strip(), journalId);
            outbox.append(merchantId, "settlement.hold_released", "RESERVE", holdId.toString(), current.currency(), Map.of(
                    "amountMinor", current.amountMinor(), "status", "RELEASED", "reason", reason.strip()));
            return released;
        });
    }

    public RefundAllocation refundAllocation(String merchantId, UUID paymentId) {
        SettlementStore.CapturedPayment cp = store.findCapture(merchantId, paymentId, false)
                .orElseThrow(() -> new DomainException("capture_not_found", "Captured payment not found", 404));
        long netRefundable = cp.capturedMinor() - cp.refundedMinor();
        if (cp.settledBatchId() == null) {
            return new RefundAllocation(paymentId, merchantId, cp.currency(), cp.capturedMinor(),
                    cp.refundedMinor(), netRefundable, false, netRefundable, 0, 0);
        }
        OperationalLedger.ExtendedBalance bal = ledger.balance(merchantId, cp.currency());
        long fromAvailable = bal.availableMinor().max(BigInteger.ZERO)
                .min(BigInteger.valueOf(netRefundable)).longValueExact();
        long remainingAfterAvailable = netRefundable - fromAvailable;
        long batchReserved = store.totalReservedForBatch(cp.settledBatchId());
        long fromReserved = Math.min(remainingAfterAvailable, batchReserved);
        return new RefundAllocation(paymentId, merchantId, cp.currency(), cp.capturedMinor(),
                cp.refundedMinor(), netRefundable, true, 0, fromAvailable, fromReserved);
    }

    public void runDueSchedules() {
        for (SettlementStore.SettlementSchedule s : store.dueSchedules(25)) {
            try {
                String key = "sched:" + s.merchantId() + ":" + s.currency() + ":" + Instant.now().toEpochMilli();
                runBatch(s.merchantId(), key, s.currency(), "SCHEDULED", null, "settlement-scheduler");
            } catch (DomainException ignored) {
                // Skip when no eligible captures exist during this cutoff window.
            } finally {
                store.advanceSchedule(s.merchantId(), s.currency(), s.cutoffMinutes());
            }
        }
    }

    public List<SettlementStore.SettlementBatch> batches(String merchantId, int limit) {
        return store.batches(merchantId, Math.min(Math.max(limit, 1), 200));
    }

    public List<SettlementStore.RollingReserve> reserves(String merchantId, int limit) {
        return store.reserves(merchantId, Math.min(Math.max(limit, 1), 200));
    }

    public List<SettlementStore.ManualHold> holds(String merchantId, int limit) {
        return store.holds(merchantId, Math.min(Math.max(limit, 1), 200));
    }

    public OperationalLedger.ExtendedBalance extendedBalance(String merchantId, String currency) {
        validateCurrency(currency);
        return ledger.balance(merchantId, currency);
    }

    public List<OperationalLedger.JournalEntry> ledgerEntries(String merchantId, int limit) {
        return ledger.entries(merchantId, Math.min(Math.max(limit, 1), 200));
    }

    private static void validateCurrency(String currency) {
        try {
            if (currency == null || !currency.matches("[A-Z]{3}") || Currency.getInstance(currency).getDefaultFractionDigits() < 0) {
                throw new IllegalArgumentException();
            }
        } catch (RuntimeException e) {
            throw new DomainException("invalid_currency", "Valid currency required", 400);
        }
    }
}
