package io.meridian.financial.movement;

import io.meridian.financial.domain.DomainException;
import io.meridian.financial.domain.JournalEntry;
import io.meridian.financial.domain.Payment;
import io.meridian.financial.merchant.MerchantService;
import io.meridian.financial.persistence.FinancialStore;
import io.meridian.financial.provider.ProviderClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Service
public class MovementService {
    private static final Set<String> SCENARIOS = Set.of("APPROVE","DECLINE","TIMEOUT_ONCE");
    private final MovementStore store;
    private final FinancialStore payments;
    private final MerchantService merchants;
    private final ProviderClient provider;
    private final TransactionTemplate tx;
    private final long settlementDelay;

    public MovementService(MovementStore store, FinancialStore payments, MerchantService merchants,
                           ProviderClient provider, TransactionTemplate tx,
                           @Value("${meridian.settlement-delay-seconds:0}") long settlementDelay) {
        if (settlementDelay<0) throw new IllegalArgumentException("Settlement delay cannot be negative");
        this.store=store;
        this.payments=payments;
        this.merchants=merchants;
        this.provider=provider;
        this.tx=tx;
        this.settlementDelay=settlementDelay;
    }

    public Balance balance(String merchant,String currency) {
        validateCurrency(currency);
        return store.balance(merchant,currency);
    }

    public Movement get(String merchant, UUID id) { return required(merchant,id,false).movement(); }

    public List<JournalEntry> journal(String merchant, UUID id) {
        required(merchant,id,false);
        return store.journal(id);
    }

    public List<Movement> refunds(String merchant,UUID paymentId) {
        payment(merchant,paymentId,false);
        return store.refunds(merchant,paymentId);
    }

    public List<Movement> list(String merchant,Movement.Type type,int limit) {
        if (limit<1 || limit>100) throw invalid("Limit must be 1 through 100");
        return store.list(merchant,type,limit);
    }

    public List<MovementStore.SettlementItem> settlementItems(String merchant,UUID id) {
        if (get(merchant,id).type()!=Movement.Type.SETTLEMENT) throw missing();
        return store.settlementItems(id);
    }

    public Movement refund(String merchant,String key,UUID paymentId,long amount,String scenario) {
        validateKey(key);
        validateAmount(amount);
        String selected=validateScenario(scenario);
        String fingerprint="REFUND:"+paymentId+":"+amount+":"+selected;
        MovementStore.Stored command=tx.execute(t->{
            payments.lockKey(merchant,key);
            var existing=store.byKey(merchant,key);
            if (existing.isPresent()) return replay(existing.get(),fingerprint);
            checkKeyUnused(merchant,key);
            merchants.requireActiveForUpdate(merchant);
            Payment snapshot=payment(merchant,paymentId,false);
            store.lockFunds(merchant,snapshot.currency());
            Payment captured=payment(merchant,paymentId,true);
            if (captured.status()!=Payment.Status.CAPTURED) throw new DomainException("invalid_payment_status","Payment must be captured",409);
            long remaining=captured.capturedMinor()-store.allocatedAgainstCapture(paymentId);
            if (amount>remaining) throw new DomainException("refund_limit","Refund exceeds remaining captured funds",409);
            String liability=PostingPolicy.pending(merchant);
            if (store.settled(paymentId)) {
                liability=PostingPolicy.available(merchant);
                store.balance(merchant,captured.currency()).requireAvailable(amount);
            }
            MovementStore.Stored pending=store.insert(merchant,key,fingerprint,Movement.Type.REFUND,Movement.Status.PENDING,
                    paymentId,null,captured.currency(),amount,0,selected,liability);
            store.event(pending.movement(),"refund.requested");
            return pending;
        });
        if (command.initialResponse()!=null) return command.initialResponse();
        return resume(command);
    }

    public Movement settle(String merchant,String key,String currency,List<UUID> paymentIds,long fee) {
        validateKey(key);
        validateCurrency(currency);
        if (paymentIds==null || paymentIds.isEmpty() || paymentIds.size()>500 || paymentIds.stream().anyMatch(Objects::isNull) || fee<0) {
            throw invalid("One to 500 payment IDs and a nonnegative fee required");
        }
        List<UUID> sorted=paymentIds.stream().sorted().distinct().toList();
        if (sorted.size()!=paymentIds.size()) throw invalid("Payment IDs must be unique");
        String fingerprint="SETTLEMENT:"+currency+":"+fee+":"+sorted;
        return tx.execute(t->{
            payments.lockKey(merchant,key);
            var existing=store.byKey(merchant,key);
            if (existing.isPresent()) return replay(existing.get(),fingerprint).movement();
            checkKeyUnused(merchant,key);
            merchants.get(merchant);
            store.lockFunds(merchant,currency);
            List<MovementStore.SettlementItem> items=new ArrayList<>();
            long gross=0;
            for (UUID id:sorted) {
                Payment payment=payment(merchant,id,true);
                if (payment.status()!=Payment.Status.CAPTURED || !currency.equals(payment.currency()) || store.settled(id)
                        || store.pendingRefund(id) || !store.captureEligible(id,settlementDelay)) {
                    throw new DomainException("settlement_ineligible","Payment is not eligible for settlement: "+id,409);
                }
                long net=payment.capturedMinor()-store.allocatedAgainstCapture(id);
                if (net<=0) throw new DomainException("settlement_ineligible","Payment has no net proceeds",409);
                if (net>Long.MAX_VALUE/2-gross) throw invalid("Settlement amount exceeds supported limit");
                gross+=net;
                items.add(new MovementStore.SettlementItem(id,net));
            }
            if (fee>gross) throw invalid("Fee exceeds settlement proceeds");
            MovementStore.Stored pending=store.insert(merchant,key,fingerprint,Movement.Type.SETTLEMENT,Movement.Status.PENDING,
                    null,null,currency,gross,fee,"APPROVE",null);
            for (var item:items) store.settlementItem(pending.movement().id(),item.paymentId(),item.amountMinor());
            long debtRecovery=store.balance(merchant,currency).outstandingDisputeDebtMinor()
                    .min(java.math.BigInteger.valueOf(gross-fee)).longValueExact();
            store.journal(PostingPolicy.settlement(pending.movement(),debtRecovery),pending.movement().id());
            Movement done=store.transition(pending.movement().id(),Movement.Status.COMPLETED).movement();
            store.initial(done);
            store.event(done,"settlement.completed");
            return done;
        });
    }

    public MovementStore.Beneficiary addBeneficiary(String merchant,String key,String name,String bankReference,String currency) {
        validateKey(key);
        validateCurrency(currency);
        if (name==null || name.isBlank() || name.length()>150 || bankReference==null
                || bankReference.isBlank() || bankReference.length()>100) throw invalid("Beneficiary name and bank reference required");
        String normalizedName=name.strip();
        String normalizedReference=bankReference.strip();
        return tx.execute(t->{
            payments.lockKey(merchant,key);
            var existing=store.beneficiaryByKey(merchant,key);
            if (existing.isPresent()) {
                var b=existing.get();
                if (!b.name().equals(normalizedName) || !b.bankReference().equals(normalizedReference) || !b.currency().equals(currency)) throw conflict();
                return b;
            }
            if (store.byKey(merchant,key).isPresent() || payments.command(merchant,key).isPresent()) throw conflict();
            return store.insertBeneficiary(merchant,key,normalizedName,normalizedReference,currency);
        });
    }

    public List<MovementStore.Beneficiary> beneficiaries(String merchant) { return store.beneficiaries(merchant); }

    public Movement requestPayout(String merchant,String key,UUID beneficiaryId,long amount,String scenario) {
        validateKey(key);
        validateAmount(amount);
        String selected=validateScenario(scenario);
        if (beneficiaryId==null) throw invalid("Beneficiary required");
        String fingerprint="PAYOUT:"+beneficiaryId+":"+amount+":"+selected;
        return tx.execute(t->{
            payments.lockKey(merchant,key);
            var existing=store.byKey(merchant,key);
            if (existing.isPresent()) return replay(existing.get(),fingerprint).initialResponse();
            checkKeyUnused(merchant,key);
            merchants.requireActiveForUpdate(merchant);
            var beneficiary=beneficiary(merchant,beneficiaryId);
            store.lockFunds(merchant,beneficiary.currency());
            store.balance(merchant,beneficiary.currency()).requireAvailable(amount);
            Movement payout=store.insert(merchant,key,fingerprint,Movement.Type.PAYOUT,Movement.Status.REQUESTED,
                    null,beneficiaryId,beneficiary.currency(),amount,0,selected,PostingPolicy.available(merchant)).movement();
            store.initial(payout);
            store.event(payout,"payout.requested");
            return payout;
        });
    }

    public Movement decidePayout(String merchant,UUID id,boolean approve) {
        return tx.execute(t->{
            if (approve) merchants.requireActiveForUpdate(merchant);
            Movement reference=required(merchant,id,false).movement();
            store.lockFunds(merchant,reference.currency());
            Movement current=required(merchant,id,true).movement();
            Movement.Status next=approve?current.approve():current.reject();
            if (next==current.status()) return current;
            Movement updated=store.transition(id,next).movement();
            store.event(updated,approve?"payout.approved":"payout.rejected");
            return updated;
        });
    }

    public Movement executePayout(String merchant,UUID id) {
        MovementStore.Stored result=tx.execute(t->{
            Movement reference=required(merchant,id,false).movement();
            if (reference.status()==Movement.Status.REQUESTED || reference.status()==Movement.Status.APPROVED) {
                merchants.requireActiveForUpdate(merchant);
            }
            store.lockFunds(merchant,reference.currency());
            MovementStore.Stored current=required(merchant,id,true);
            Movement.Status next=current.movement().execute();
            if (next==current.movement().status()) return current;
            MovementStore.Stored pending=store.transition(id,next);
            store.event(pending.movement(),"payout.execution_requested");
            return pending;
        });
        return resume(result);
    }

    public Movement resume(MovementStore.Stored candidate) {
        Movement current=required(candidate.movement().merchantId(),candidate.movement().id(),false).movement();
        if (current.status()!=Movement.Status.PENDING) return current;
        String reference=current.type()==Movement.Type.PAYOUT?beneficiary(current.merchantId(),current.beneficiaryId()).bankReference():null;
        ProviderClient.TransferResult result=provider.transfer(current,reference);
        return complete(current,result);
    }

    private Movement complete(Movement reference,ProviderClient.TransferResult result) {
        if (result==null || !reference.id().equals(result.movementId()) || !Objects.equals(reference.paymentId(),result.paymentId())
                || reference.type()!=result.type() || reference.amountMinor()!=result.amountMinor()
                || !reference.currency().equals(result.currency()) || result.outcome()==null) {
            throw new DomainException("provider_result_mismatch","Provider result differs from movement",409);
        }
        return tx.execute(t->{
            store.lockFunds(reference.merchantId(),reference.currency());
            var stored=required(reference.merchantId(),reference.id(),true);
            Movement m=stored.movement();
            Movement.Status target=result.outcome()==Payment.Outcome.APPROVED?Movement.Status.COMPLETED:Movement.Status.DECLINED;
            if (m.status()!=Movement.Status.PENDING) {
                if (m.status()!=target) throw new DomainException("provider_result_mismatch","Conflicting movement outcome",409);
                return m;
            }
            if (target==Movement.Status.COMPLETED) {
                JournalEntry journal=m.type()==Movement.Type.REFUND?PostingPolicy.refund(m,stored.liability()):PostingPolicy.payout(m);
                store.journal(journal,m.id());
            }
            Movement updated=store.transition(m.id(),target).movement();
            if (m.type()==Movement.Type.REFUND) store.initial(updated);
            store.event(updated,m.type().name().toLowerCase(java.util.Locale.ROOT)+"."+target.name().toLowerCase(java.util.Locale.ROOT));
            return updated;
        });
    }

    private MovementStore.Beneficiary beneficiary(String merchant,UUID id) {
        return store.beneficiary(merchant,id).orElseThrow(()->new DomainException("beneficiary_not_found","Beneficiary not found",404));
    }

    private MovementStore.Stored required(String merchant,UUID id,boolean lock) {
        return store.byId(merchant,id,lock).orElseThrow(MovementService::missing);
    }

    private Payment payment(String merchant,UUID id,boolean lock) {
        return payments.payment(merchant,id,lock).orElseThrow(()->new DomainException("payment_not_found","Payment not found",404));
    }

    private MovementStore.Stored replay(MovementStore.Stored stored,String fingerprint) {
        if (!stored.fingerprint().equals(fingerprint)) throw conflict();
        return stored;
    }

    private void checkKeyUnused(String merchant,String key) {
        if (payments.command(merchant,key).isPresent() || store.beneficiaryByKey(merchant,key).isPresent()) throw conflict();
    }

    private void validateKey(String key) {
        if (key==null || key.isBlank() || key.length()>200) throw invalid("Valid idempotency key required");
    }

    private void validateAmount(long amount) {
        if (amount<=0) throw invalid("Positive minor-unit amount required");
    }

    private void validateCurrency(String currency) {
        try {
            if (currency==null || !currency.matches("[A-Z]{3}") || Currency.getInstance(currency).getDefaultFractionDigits()<0) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException e) { throw invalid("Valid currency required"); }
    }

    private String validateScenario(String scenario) {
        String selected=scenario==null?"APPROVE":scenario;
        if (!SCENARIOS.contains(selected)) throw invalid("Unknown simulation scenario");
        return selected;
    }

    private static DomainException invalid(String reason) { return new DomainException("invalid_request",reason,400); }
    private static DomainException missing() { return new DomainException("movement_not_found","Movement not found",404); }
    private static DomainException conflict() { return new DomainException("idempotency_conflict","Idempotency key already used for a different request",409); }
}
