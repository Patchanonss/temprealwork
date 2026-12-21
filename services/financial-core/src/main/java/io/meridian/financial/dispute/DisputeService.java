package io.meridian.financial.dispute;

import io.meridian.financial.domain.DomainException;
import io.meridian.financial.domain.Payment;
import io.meridian.financial.merchant.MerchantService;
import io.meridian.financial.movement.MovementStore;
import io.meridian.financial.persistence.FinancialStore;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigInteger;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

@Service
public class DisputeService {
    private final DisputeStore store;
    private final FinancialStore payments;
    private final MovementStore funds;
    private final MerchantService merchants;
    private final TransactionTemplate tx;

    public DisputeService(DisputeStore store,FinancialStore payments,MovementStore funds,MerchantService merchants,TransactionTemplate tx) {
        this.store=store; this.payments=payments; this.funds=funds; this.merchants=merchants; this.tx=tx;
    }

    public Dispute open(String merchant,UUID paymentId,String reference,long amount,String reason,Instant deadline) {
        if (paymentId==null || reference==null || reference.isBlank() || reference.length()>150 || amount<=0
                || reason==null || reason.isBlank() || reason.length()>100 || deadline==null) throw invalid("Valid chargeback reference, amount, reason and deadline required");
        Instant normalized=deadline.truncatedTo(ChronoUnit.MICROS);
        merchants.get(merchant);
        return tx.execute(t->{
            payments.lockKey(merchant,"dispute:"+reference);
            var existing=store.byReference(merchant,reference);
            if (existing.isPresent()) {
                Dispute d=existing.get();
                if (!d.paymentId().equals(paymentId) || d.amountMinor()!=amount || !d.reason().equals(reason) || !d.deadline().equals(normalized)) {
                    throw new DomainException("dispute_reference_conflict","Chargeback reference already has different terms",409);
                }
                return d;
            }
            Payment snapshot=payment(merchant,paymentId,false);
            funds.lockFunds(merchant,snapshot.currency());
            Payment capture=payment(merchant,paymentId,true);
            if (capture.status()!=Payment.Status.CAPTURED || amount>capture.capturedMinor()-funds.allocatedAgainstCapture(paymentId)) {
                throw new DomainException("dispute_limit","Dispute exceeds the unallocated captured amount",409);
            }
            long spendable=funds.balance(merchant,capture.currency()).availableMinor().min(BigInteger.valueOf(amount)).longValueExact();
            var allocation=DisputePostingPolicy.Allocation.allocate(amount,funds.settled(paymentId),spendable);
            Dispute d=store.insert(merchant,paymentId,reference,capture.currency(),amount,reason,normalized,allocation);
            store.post(d.id(),"CHARGEBACK",DisputePostingPolicy.chargeback(d));
            store.event(d.id(),"dispute.opened",reason);
            return d;
        });
    }

    public Dispute get(String merchant,UUID id) { return required(merchant,id,false); }

    public List<Dispute> list(String merchant,Dispute.Status status,int limit) {
        merchants.get(merchant);
        if (limit<1 || limit>200) throw invalid("Limit must be 1 through 200");
        return store.list(merchant,status,limit);
    }

    public DisputeStore.Evidence addEvidence(String merchant,UUID id,String reference,String description) {
        if (reference==null || reference.isBlank() || reference.length()>150 || description==null
                || description.isBlank() || description.length()>2000) throw invalid("Evidence reference and description required");
        return tx.execute(t->{
            Dispute d=required(merchant,id,true);
            var existing=store.evidence(id,reference);
            if (existing.isPresent()) {
                if (!existing.get().description().equals(description)) throw new DomainException("evidence_conflict","Evidence reference already exists",409);
                return existing.get();
            }
            d.requireOpen(Instant.now());
            return store.addEvidence(id,reference,description);
        });
    }

    public Dispute submit(String merchant,UUID id) {
        return tx.execute(t->{
            Dispute d=lockCase(merchant,id);
            if (d.status()==Dispute.Status.EVIDENCE_SUBMITTED) return d;
            d.requireOpen(Instant.now());
            if (store.evidence(id).isEmpty()) throw new DomainException("evidence_required","Evidence required before submission",409);
            Dispute updated=store.transition(id,Dispute.Status.EVIDENCE_SUBMITTED,null);
            store.event(id,"dispute.evidence_submitted",null);
            return updated;
        });
    }

    public Dispute resolve(String merchant,UUID id,Dispute.Outcome outcome,String reason,boolean accept) {
        if (outcome==null || reason==null || reason.isBlank() || reason.length()>500) throw invalid("Outcome and resolution reason required");
        return tx.execute(t->{
            Dispute d=lockCase(merchant,id);
            Dispute.Status status=d.resolve(outcome,Instant.now(),accept);
            if (status==d.status()) return d;
            if (status==Dispute.Status.WON) {
                long debt=funds.balance(merchant,d.currency()).outstandingDisputeDebtMinor()
                        .min(BigInteger.valueOf(d.amountMinor())).longValueExact();
                store.post(id,"REVERSAL",DisputePostingPolicy.reversal(d,funds.settled(d.paymentId()),debt));
            }
            Dispute updated=store.transition(id,status,reason);
            store.event(id,status==Dispute.Status.WON?"dispute.won":"dispute.lost",reason);
            return updated;
        });
    }

    public List<DisputeStore.Evidence> evidence(String merchant,UUID id) { get(merchant,id); return store.evidence(id); }
    public List<DisputeStore.Event> history(String merchant,UUID id) { get(merchant,id); return store.events(id); }
    public List<DisputeStore.Accounting> accounting(String merchant,UUID id) { get(merchant,id); return store.accounting(id); }

    private Dispute lockCase(String merchant,UUID id) {
        Dispute reference=required(merchant,id,false);
        funds.lockFunds(merchant,reference.currency());
        payment(merchant,reference.paymentId(),true);
        return required(merchant,id,true);
    }

    private Dispute required(String merchant,UUID id,boolean lock) {
        return store.find(merchant,id,lock).orElseThrow(()->new DomainException("dispute_not_found","Dispute not found",404));
    }

    private Payment payment(String merchant,UUID id,boolean lock) {
        return payments.payment(merchant,id,lock).orElseThrow(()->new DomainException("payment_not_found","Payment not found",404));
    }

    private static DomainException invalid(String message) { return new DomainException("invalid_dispute",message,400); }
}
