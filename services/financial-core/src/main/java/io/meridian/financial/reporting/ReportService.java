package io.meridian.financial.reporting;

import io.meridian.financial.domain.DomainException;
import io.meridian.financial.merchant.MerchantService;
import io.meridian.financial.movement.Balance;
import io.meridian.financial.movement.MovementStore;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

@Service
public class ReportService {
    public record Statement(String merchantId,String currency,Instant from,Instant to,List<FinancialActivity> items,
                            List<ActivityStore.Total> totals,ActivityStore.PostedBalance opening,
                            ActivityStore.PostedBalance closing,String nextCursor) {}
    public record Dashboard(String merchantId,String currency,Balance balance,ActivityStore.Dashboard counts) {}

    private final ActivityStore store;
    private final MovementStore funds;
    private final MerchantService merchants;
    private final TransactionTemplate readTransaction;

    public ReportService(ActivityStore store,MovementStore funds,MerchantService merchants,PlatformTransactionManager manager) {
        this.store=store; this.funds=funds; this.merchants=merchants;
        this.readTransaction=new TransactionTemplate(manager);
        readTransaction.setReadOnly(true);
        readTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    public Statement statement(String merchant,ReportPeriod period,String cursor,int limit) {
        if (limit<1 || limit>10000) throw new DomainException("invalid_limit","Limit must be 1 through 10000",400);
        ActivityStore.Cursor after=decode(cursor);
        if (after!=null && (after.occurredAt().isBefore(period.from()) || !after.occurredAt().isBefore(period.to()))) {
            throw new DomainException("invalid_cursor","Cursor is outside report period",400);
        }
        return readTransaction.execute(t->{
            List<FinancialActivity> rows=store.activity(merchant,period,after,limit+1);
            boolean more=rows.size()>limit;
            List<FinancialActivity> page=more?List.copyOf(rows.subList(0,limit)):rows;
            return new Statement(merchant,period.currency(),period.from(),period.to(),page,store.totals(merchant,period),
                    store.balanceAt(merchant,period.currency(),period.from()),store.balanceAt(merchant,period.currency(),period.to()),
                    more?encode(page.get(page.size()-1)):null);
        });
    }

    public Dashboard dashboard(String merchant,String currency) {
        merchants.get(merchant);
        new ReportPeriod(currency,Instant.EPOCH,Instant.EPOCH.plusSeconds(1));
        return readTransaction.execute(t->new Dashboard(merchant,currency,funds.balance(merchant,currency),store.dashboard(merchant,currency)));
    }

    private String encode(FinancialActivity item) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString((item.occurredAt()+"|"+item.journalId()).getBytes(StandardCharsets.UTF_8));
    }

    private ActivityStore.Cursor decode(String token) {
        if (token==null || token.isBlank()) return null;
        try {
            if (token.length()>200) throw new IllegalArgumentException();
            String[] parts=new String(Base64.getUrlDecoder().decode(token),StandardCharsets.UTF_8).split("\\|",-1);
            if (parts.length!=2) throw new IllegalArgumentException();
            return new ActivityStore.Cursor(Instant.parse(parts[0]),UUID.fromString(parts[1]));
        } catch (RuntimeException e) {
            throw new DomainException("invalid_cursor","Invalid report cursor",400);
        }
    }
}
