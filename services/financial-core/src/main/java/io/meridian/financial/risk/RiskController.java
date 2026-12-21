package io.meridian.financial.risk;

import io.meridian.financial.merchant.OpsAccess;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@OpsAccess
@RequestMapping("/ops/v1/merchants/{merchantId}")
public class RiskController {
    public record PolicyRequest(long maxAmountMinor,long reviewAmountMinor,int velocityLimit,int windowSeconds) {}
    public record ReviewRequest(String reason) {}
    private final RiskService risk;

    public RiskController(RiskService risk) { this.risk=risk; }

    @PutMapping("/risk-policies/{currency}")
    public RiskPolicy configure(@PathVariable String merchantId,@PathVariable String currency,@RequestBody PolicyRequest p) {
        return risk.configure(merchantId,currency,p.maxAmountMinor(),p.reviewAmountMinor(),p.velocityLimit(),p.windowSeconds());
    }

    @GetMapping("/risk-policies/{currency}")
    public RiskPolicy policy(@PathVariable String merchantId,@PathVariable String currency) { return risk.policy(merchantId,currency); }

    @GetMapping("/risk-assessments")
    public List<RiskAssessment> list(@PathVariable String merchantId,@RequestParam(required=false) RiskAssessment.Status status,
                                     @RequestParam(defaultValue="100") int limit) {
        return risk.list(merchantId,status,limit);
    }

    @GetMapping("/risk-assessments/{id}")
    public RiskAssessment get(@PathVariable String merchantId,@PathVariable UUID id) { return risk.get(merchantId,id); }

    @PostMapping("/risk-assessments/{id}/approve")
    public RiskAssessment approve(@PathVariable String merchantId,@PathVariable UUID id,@RequestBody ReviewRequest request) {
        return risk.review(merchantId,id,true,request.reason());
    }

    @PostMapping("/risk-assessments/{id}/reject")
    public RiskAssessment reject(@PathVariable String merchantId,@PathVariable UUID id,@RequestBody ReviewRequest request) {
        return risk.review(merchantId,id,false,request.reason());
    }

    @GetMapping("/risk-assessments/{id}/history")
    public List<RiskStore.Event> history(@PathVariable String merchantId,@PathVariable UUID id) { return risk.history(merchantId,id); }
}
