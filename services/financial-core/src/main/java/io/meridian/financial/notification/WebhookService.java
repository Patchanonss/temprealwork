package io.meridian.financial.notification;

import io.meridian.financial.domain.DomainException;
import io.meridian.financial.identity.OpaqueTokens;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static io.meridian.financial.notification.WebhookModels.*;

@Service
public class WebhookService {
    private final WebhookStore store;
    private final WebhookTarget targets;
    private final OpaqueTokens tokens;
    private final TransactionTemplate tx;
    private final int maxAttempts;
    private final int retrySeconds;
    private final int leaseSeconds;

    public WebhookService(WebhookStore store,WebhookTarget targets,OpaqueTokens tokens,TransactionTemplate tx,
                          @Value("${meridian.webhook-max-attempts:5}") int maxAttempts,
                          @Value("${meridian.webhook-retry-seconds:1}") int retrySeconds,
                          @Value("${meridian.webhook-lease-seconds:30}") int leaseSeconds) {
        if (maxAttempts<1 || maxAttempts>20 || retrySeconds<1 || retrySeconds>300 || leaseSeconds<5 || leaseSeconds>300) {
            throw new IllegalArgumentException("Invalid webhook retry or lease settings");
        }
        this.store=store; this.targets=targets; this.tokens=tokens; this.tx=tx;
        this.maxAttempts=maxAttempts; this.retrySeconds=retrySeconds; this.leaseSeconds=leaseSeconds;
    }

    public CreatedSubscription create(String merchant,String name,String url,List<String> types) {
        if (name==null || name.isBlank() || name.length()>120 || types==null || types.isEmpty() || types.size()>50
                || types.stream().anyMatch(t->t==null || !t.matches("\\*|[a-z]+\\.[a-z_]+"))) {
            throw invalid("Subscription name and valid event types required");
        }
        List<String> selected=types.stream().distinct().sorted().toList();
        if (selected.size()!=types.size() || (selected.contains("*") && selected.size()!=1)) throw invalid("Event types must be distinct");
        String target=targets.validate(url);
        return tx.execute(t->{
            String secret=tokens.create("mdw_");
            var subscription=store.create(merchant,name.strip(),target,selected,secret).orElseThrow(()->
                    new DomainException("subscription_exists","Subscription name already exists",409));
            return CreatedSubscription.from(subscription,secret);
        });
    }

    public List<Subscription> subscriptions(String merchant) { return store.subscriptions(merchant); }

    public void disable(String merchant,UUID id) {
        tx.executeWithoutResult(t->{ requiredSubscription(merchant,id,true); store.disable(id); });
    }

    public List<Delivery> deliveries(String merchant,UUID subscription,int limit) {
        return deliveries(merchant,subscription,null,null,null,null,limit);
    }

    public List<Delivery> deliveries(String merchant,UUID subscription,Status status,java.time.Instant from,
                                     java.time.Instant to,String cursor,int limit) {
        requiredSubscription(merchant,subscription,false);
        if (limit<1 || limit>200) throw invalid("Limit must be 1 through 200");
        if (from!=null && to!=null && !from.isBefore(to)) throw invalid("'from' must be before 'to'");
        WebhookStore.DeliveryCursor decoded=null;
        if (cursor!=null && !cursor.isBlank()) {
            try {
                if (cursor.length()>200) throw new IllegalArgumentException();
                String[] parts=new String(java.util.Base64.getUrlDecoder().decode(cursor),java.nio.charset.StandardCharsets.UTF_8).split("\\|",-1);
                if (parts.length!=2) throw new IllegalArgumentException();
                decoded=new WebhookStore.DeliveryCursor(java.time.Instant.parse(parts[0]),UUID.fromString(parts[1]));
            } catch (RuntimeException e) {
                throw invalid("Invalid delivery cursor");
            }
        }
        return store.deliveries(subscription,status,from,to,decoded,limit);
    }

    public List<Attempt> attempts(String merchant,UUID subscription,UUID delivery) {
        requiredSubscription(merchant,subscription,false);
        requiredDelivery(subscription,delivery,false);
        return store.attempts(delivery);
    }

    public Delivery retry(String merchant,UUID subscription,UUID delivery) {
        return tx.execute(t->{
            Subscription s=requiredSubscription(merchant,subscription,true);
            if (!s.active()) throw new DomainException("subscription_disabled","Subscription is disabled",409);
            var current=requiredDelivery(subscription,delivery,true);
            if (current.delivery().status()!=Status.DEAD) throw new DomainException("invalid_delivery_status","Only dead deliveries can be retried",409);
            store.replay(delivery);
            return requiredDelivery(subscription,delivery,false).delivery();
        });
    }

    public List<Lease> claim(int limit) {
        if (limit<1 || limit>25) throw invalid("Claim limit must be 1 through 25");
        return tx.execute(t->{
            store.materialize(100);
            List<Lease> leases=new ArrayList<>();
            for (UUID id:store.due(limit)) {
                WebhookStore.Claimed current=store.delivery(id,true).orElseThrow();
                if (current.delivery().status()==Status.IN_FLIGHT) store.finishExpired(current);
                if (!current.subscriptionActive()) {
                    store.finishDelivery(id,Status.CANCELED,current.delivery().lastStatusCode(),"Subscription disabled",0);
                } else if (current.delivery().cycleAttempts()>=maxAttempts) {
                    store.finishDelivery(id,Status.DEAD,current.delivery().lastStatusCode(),"Delivery attempts exhausted",0);
                } else {
                    store.lease(id,UUID.randomUUID(),leaseSeconds);
                    leases.add(store.leasePayload(id));
                }
            }
            return leases;
        });
    }

    public Delivery complete(UUID id,Result result) {
        if (result==null || result.leaseToken()==null || (result.statusCode()==null && (result.error()==null || result.error().isBlank()))
                || (result.statusCode()!=null && (result.statusCode()<100 || result.statusCode()>599))
                || (result.error()!=null && result.error().length()>300)) throw invalid("Valid delivery outcome required");
        return tx.execute(t->{
            WebhookStore.Claimed current=store.delivery(id,true).orElseThrow(WebhookService::missingDelivery);
            Delivery delivery=current.delivery();
            if (delivery.status()!=Status.IN_FLIGHT || !Objects.equals(current.leaseToken(),result.leaseToken())) {
                throw new DomainException("stale_delivery_lease","Delivery lease is no longer active",409);
            }
            Status next;
            int delay=0;
            if (result.successful()) next=Status.DELIVERED;
            else if (!current.subscriptionActive()) next=Status.CANCELED;
            else if (delivery.cycleAttempts()>=maxAttempts) next=Status.DEAD;
            else {
                next=Status.RETRYING;
                delay=Math.min(300,retrySeconds*(1<<Math.min(8,delivery.cycleAttempts()-1)));
            }
            String outcome=result.successful()?"DELIVERED":next==Status.CANCELED?"CANCELED":"FAILED";
            store.finishAttempt(id,result.leaseToken(),outcome,result.statusCode(),result.error());
            store.finishDelivery(id,next,result.statusCode(),result.error(),delay);
            return store.delivery(id,false).orElseThrow().delivery();
        });
    }

    private Subscription requiredSubscription(String merchant,UUID id,boolean lock) {
        return store.subscription(merchant,id,lock).orElseThrow(()->new DomainException("subscription_not_found","Webhook subscription not found",404));
    }
    private WebhookStore.Claimed requiredDelivery(UUID subscription,UUID id,boolean lock) {
        return store.delivery(id,lock).filter(d->d.delivery().subscriptionId().equals(subscription)).orElseThrow(WebhookService::missingDelivery);
    }
    private static DomainException missingDelivery() { return new DomainException("delivery_not_found","Webhook delivery not found",404); }
    private static DomainException invalid(String message) { return new DomainException("invalid_webhook_request",message,400); }
}
