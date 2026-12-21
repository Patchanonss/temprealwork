package io.meridian.financial.risk;

import io.meridian.financial.domain.DomainException;
import io.meridian.financial.domain.Payment;
import io.meridian.financial.merchant.MerchantService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Currency;
import java.util.List;
import java.util.UUID;

@Service
public class RiskService {
    private final RiskStore store;
    private final MerchantService merchants;
    private final TransactionTemplate tx;

    public RiskService(RiskStore store,MerchantService merchants,TransactionTemplate tx) {
        this.store=store; this.merchants=merchants; this.tx=tx;
    }

    public RiskPolicy configure(String merchant,String currency,long max,long review,int velocity,int window) {
        validateCurrency(currency);
        merchants.get(merchant);
        RiskPolicy proposed=new RiskPolicy(merchant,currency,max,review,velocity,window,0);
        return tx.execute(t->{ store.lock(merchant,currency); return store.save(proposed); });
    }

    public RiskPolicy policy(String merchant,String currency) {
        return store.policy(merchant,currency).orElseThrow(()->new DomainException("risk_policy_not_found","Risk policy not found",404));
    }

    // The caller holds the payment row lock and commits the assessment before reporting a denial.
    public RiskAssessment assess(Payment payment) {
        store.lock(payment.merchantId(),payment.currency());
        var existing=store.payment(payment.id());
        if (existing.isPresent()) return existing.get();
        var policy=store.policy(payment.merchantId(),payment.currency());
        long velocity=policy.map(p->store.velocity(payment.merchantId(),payment.currency(),p.windowSeconds())).orElse(0L);
        RiskPolicy.Decision result=policy.map(p->p.evaluate(payment.amountMinor(),velocity))
                .orElse(new RiskPolicy.Decision(RiskAssessment.Status.ALLOW,"NO_POLICY"));
        RiskAssessment assessment=store.insert(payment,policy.map(RiskPolicy::revision).orElse(null),velocity,result);
        store.event(assessment,result.reason());
        return assessment;
    }

    public RiskAssessment get(String merchant,UUID id) {
        return store.assessment(merchant,id,false).orElseThrow(RiskService::missing);
    }

    public RiskAssessment review(String merchant,UUID id,boolean approve,String reason) {
        if (reason==null || reason.isBlank() || reason.length()>500) throw new DomainException("invalid_review_reason","Review reason required",400);
        return tx.execute(t->{
            RiskAssessment current=store.assessment(merchant,id,true).orElseThrow(RiskService::missing);
            RiskAssessment.Status next=current.review(approve);
            if (next==current.status()) return current;
            RiskAssessment updated=store.review(id,next,reason.strip());
            store.event(updated,reason.strip());
            return updated;
        });
    }

    public List<RiskAssessment> list(String merchant,RiskAssessment.Status status,int limit) {
        merchants.get(merchant);
        if (limit<1 || limit>200) throw new DomainException("invalid_limit","Limit must be 1 through 200",400);
        return store.list(merchant,status,limit);
    }

    public List<RiskStore.Event> history(String merchant,UUID id) {
        get(merchant,id); return store.events(id);
    }

    private static void validateCurrency(String currency) {
        try { if (!currency.matches("[A-Z]{3}") || Currency.getInstance(currency).getDefaultFractionDigits()<0) throw new IllegalArgumentException(); }
        catch (RuntimeException e) { throw new DomainException("invalid_currency","Valid currency required",400); }
    }

    private static DomainException missing() {
        return new DomainException("risk_assessment_not_found","Risk assessment not found",404);
    }
}
