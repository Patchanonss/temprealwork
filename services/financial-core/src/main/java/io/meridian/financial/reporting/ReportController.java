package io.meridian.financial.reporting;

import io.meridian.financial.merchant.MerchantAccess;
import io.meridian.financial.merchant.OpsAccess;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;

@RestController
public class ReportController {
    private final ReportService reports;
    public ReportController(ReportService reports) { this.reports=reports; }

    @MerchantAccess
    @GetMapping("/v1/merchants/{merchantId}/reports/statement")
    public ReportService.Statement statement(@PathVariable String merchantId,@RequestParam String currency,
                                            @RequestParam Instant from,@RequestParam Instant to,
                                            @RequestParam(required=false) String cursor,@RequestParam(defaultValue="200") int limit) {
        return reports.statement(merchantId,new ReportPeriod(currency,from,to),cursor,limit);
    }

    @OpsAccess
    @GetMapping("/ops/v1/merchants/{merchantId}/reports/dashboard")
    public ReportService.Dashboard dashboard(@PathVariable String merchantId,@RequestParam String currency) {
        return reports.dashboard(merchantId,currency);
    }
}
