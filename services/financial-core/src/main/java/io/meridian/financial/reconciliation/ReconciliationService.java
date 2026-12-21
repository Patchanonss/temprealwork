package io.meridian.financial.reconciliation;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.meridian.financial.domain.DomainException;
import io.meridian.financial.merchant.MerchantService;
import io.meridian.financial.reporting.ActivityStore;
import io.meridian.financial.reporting.FinancialActivity;
import io.meridian.financial.reporting.ReportPeriod;
import io.meridian.financial.provider.ProviderClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.MessageDigest;
import java.util.*;

@Service
public class ReconciliationService {
    private static final int MAX_LINES=10000;
    private final ReconciliationStore store;
    private final ActivityStore activity;
    private final MerchantService merchants;
    private final TransactionTemplate tx;
    private final ObjectMapper json;
    private final ProviderClient provider;
    private final StatementMatcher matcher=new StatementMatcher();

    public ReconciliationService(ReconciliationStore store,ActivityStore activity,MerchantService merchants,
                                 TransactionTemplate tx,ObjectMapper json,ProviderClient provider) {
        this.store=store; this.activity=activity; this.merchants=merchants; this.tx=tx; this.json=json; this.provider=provider;
    }

    public ReconciliationRun importStatement(String merchant,String providerReference,ReportPeriod period,List<StatementMatcher.Line> source,List<FinancialActivity.Type> requestedTypes) {
        List<FinancialActivity.Type> types=requestedTypes==null?List.of(FinancialActivity.Type.values()):requestedTypes.stream().filter(Objects::nonNull).distinct().sorted().toList();
        if (types.isEmpty() || requestedTypes!=null && types.size()!=requestedTypes.size()) throw invalid("Distinct activity types required");
        String scope=String.join(",",types.stream().map(Enum::name).toList());
        if (providerReference==null || providerReference.isBlank() || providerReference.length()>150 || source==null || source.size()>MAX_LINES) {
            throw invalid("Provider reference and up to 10000 statement lines required");
        }
        Set<String> lineIds=new HashSet<>();
        for (var line:source) {
            if (line==null || line.lineId()==null || line.lineId().isBlank() || line.lineId().length()>150 || line.type()==null
                    || line.reference()==null || !types.contains(line.type()) || line.amountMinor()<0 || line.feeMinor()<0 || !lineIds.add(line.lineId())) {
                throw invalid("Statement lines require unique line IDs, reference, type and nonnegative amounts");
            }
        }
        List<StatementMatcher.Line> lines=source.stream().sorted(Comparator.comparing(StatementMatcher.Line::lineId)).toList();
        String fingerprint=fingerprint(period,lines,types);
        merchants.get(merchant);
        return tx.execute(t->{
            store.lockReference(merchant,providerReference);
            var existing=store.reference(merchant,providerReference);
            if (existing.isPresent()) {
                if (!existing.get().fingerprint().equals(fingerprint)) throw new DomainException("statement_reference_conflict","Statement reference already has different contents",409);
                return existing.get().run();
            }
            List<FinancialActivity> expected=activity.reconciliationActivity(merchant,period,scope,MAX_LINES+1);
            if (expected.size()>MAX_LINES) throw invalid("Internal activity exceeds 10000 rows; split statement period");
            StatementMatcher.Result result=matcher.match(expected,lines);
            UUID id=store.insertRun(merchant,providerReference,period,fingerprint,scope,expected.size(),lines.size(),result.exceptionCount());
            for (var match:result.lines()) {
                UUID line=store.line(id,match);
                for (var issue:match.issues()) store.issue(id,line,issue);
            }
            for (var issue:result.missing()) store.issue(id,null,issue);
            return required(merchant,id,false);
        });
    }

    public ReconciliationRun importProvider(String merchant,ReportPeriod period) {
        merchants.get(merchant);
        ProviderClient.ProviderStatement report=provider.statement(merchant,period);
        if (report==null || !merchant.equals(report.merchantId()) || !period.currency().equals(report.currency())
                || !period.from().equals(report.from()) || !period.to().equals(report.to()) || report.types()==null) {
            throw new DomainException("provider_statement_mismatch","Provider statement does not match the requested period",502);
        }
        return importStatement(merchant,report.providerReference(),period,report.lines(),report.types());
    }

    public ReconciliationRun get(String merchant,UUID id) { return required(merchant,id,false); }

    public List<ReconciliationRun> list(String merchant,int limit) {
        merchants.get(merchant);
        if (limit<1 || limit>200) throw invalid("Limit must be 1 through 200");
        return store.runs(merchant,limit);
    }

    public List<ReconciliationStore.ImportedLine> lines(String merchant,UUID run) { get(merchant,run); return store.lines(run); }
    public List<ReconciliationException> exceptions(String merchant,UUID run) { get(merchant,run); return store.exceptions(run); }
    public List<ReconciliationStore.Event> history(String merchant,UUID run,UUID id) {
        get(merchant,run); requiredException(run,id,false); return store.history(id);
    }

    public ReconciliationException advance(String merchant,UUID run,UUID id,boolean resolve,String reason,UUID journal) {
        if (reason==null || reason.isBlank() || reason.length()>500 || !resolve && journal!=null) throw invalid("Review reason required; a correction journal is only accepted at resolution");
        return tx.execute(t->{
            ReconciliationRun r=required(merchant,run,true);
            ReconciliationException current=requiredException(run,id,true);
            ReconciliationException.Status next=current.advance(resolve);
            if (next==current.status()) return current;
            if (journal!=null && !store.matchingJournal(merchant,r.currency(),journal)) throw invalid("Correction journal must belong to merchant and currency");
            ReconciliationException updated=store.transition(id,next,reason.strip(),journal);
            store.event(id,next,reason.strip());
            if (resolve) store.closeIfResolved(run);
            return updated;
        });
    }

    private ReconciliationRun required(String merchant,UUID id,boolean lock) {
        return store.run(merchant,id,lock).map(ReconciliationStore.Stored::run).orElseThrow(()->
                new DomainException("reconciliation_not_found","Reconciliation run not found",404));
    }

    private ReconciliationException requiredException(UUID run,UUID id,boolean lock) {
        return store.exception(run,id,lock).orElseThrow(()->new DomainException("exception_not_found","Reconciliation exception not found",404));
    }

    private String fingerprint(ReportPeriod period,List<StatementMatcher.Line> lines,List<FinancialActivity.Type> types) {
        try {
            byte[] bytes=json.writeValueAsBytes(types.size()==FinancialActivity.Type.values().length?List.of(period,lines):List.of(period,lines,types));
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) { throw new IllegalStateException("Cannot fingerprint statement",e); }
    }

    private static DomainException invalid(String message) { return new DomainException("invalid_statement",message,400); }
}
