package io.meridian.financial.reconciliation;

import io.meridian.financial.merchant.OpsAccess;
import io.meridian.financial.reporting.ReportPeriod;
import io.meridian.financial.reporting.FinancialActivity;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@OpsAccess
@RequestMapping("/ops/v1/merchants/{merchantId}/reconciliation-runs")
public class ReconciliationController {
    public record ImportRequest(String providerReference,String currency,Instant from,Instant to,List<StatementMatcher.Line> lines,List<FinancialActivity.Type> types) {}
    public record ResolutionRequest(String reason,UUID resolutionJournalId) {}
    private final ReconciliationService reconciliation;

    public ReconciliationController(ReconciliationService reconciliation) { this.reconciliation=reconciliation; }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ReconciliationRun importStatement(@PathVariable String merchantId,@RequestBody ImportRequest request) {
        return reconciliation.importStatement(merchantId,request.providerReference(),
                new ReportPeriod(request.currency(),request.from(),request.to()),request.lines(),request.types());
    }

    @PostMapping("/from-provider")
    @ResponseStatus(HttpStatus.CREATED)
    public ReconciliationRun importProvider(@PathVariable String merchantId,@RequestParam String currency,
                                            @RequestParam Instant from,@RequestParam Instant to) {
        return reconciliation.importProvider(merchantId,new ReportPeriod(currency,from,to));
    }

    @GetMapping
    public List<ReconciliationRun> list(@PathVariable String merchantId,@RequestParam(defaultValue="100") int limit) { return reconciliation.list(merchantId,limit); }

    @GetMapping("/{id}")
    public ReconciliationRun get(@PathVariable String merchantId,@PathVariable UUID id) { return reconciliation.get(merchantId,id); }

    @GetMapping("/{id}/lines")
    public List<ReconciliationStore.ImportedLine> lines(@PathVariable String merchantId,@PathVariable UUID id) { return reconciliation.lines(merchantId,id); }

    @GetMapping("/{id}/exceptions")
    public List<ReconciliationException> exceptions(@PathVariable String merchantId,@PathVariable UUID id) { return reconciliation.exceptions(merchantId,id); }

    @PostMapping("/{id}/exceptions/{exceptionId}/investigate")
    public ReconciliationException investigate(@PathVariable String merchantId,@PathVariable UUID id,
                                               @PathVariable UUID exceptionId,@RequestBody ResolutionRequest request) {
        return reconciliation.advance(merchantId,id,exceptionId,false,request.reason(),request.resolutionJournalId());
    }

    @PostMapping("/{id}/exceptions/{exceptionId}/resolve")
    public ReconciliationException resolve(@PathVariable String merchantId,@PathVariable UUID id,
                                           @PathVariable UUID exceptionId,@RequestBody ResolutionRequest request) {
        return reconciliation.advance(merchantId,id,exceptionId,true,request.reason(),request.resolutionJournalId());
    }

    @GetMapping("/{id}/exceptions/{exceptionId}/history")
    public List<ReconciliationStore.Event> history(@PathVariable String merchantId,@PathVariable UUID id,@PathVariable UUID exceptionId) {
        return reconciliation.history(merchantId,id,exceptionId);
    }
}
