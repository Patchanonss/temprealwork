package io.meridian.risk.risk;

import io.meridian.risk.auth.OperatorPrincipal;
import io.meridian.risk.auth.OpsAccess;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/ops/v1/merchants/{merchantId}")
public class RiskController {
    public record PolicyRequest(long maxAmountMinor, long reviewAmountMinor, int velocityLimit,
                                int windowSeconds, Long maxExposureMinor) {}
    public record TierRequest(String tier, Integer amountMultiplierBps, Integer velocityMultiplierBps) {}
    public record RuleRequest(String name, RiskRule.RuleType ruleType, String currency, Long thresholdMinor,
                              Integer velocityLimit, Integer windowSeconds, List<String> values,
                              RiskRule.Action action, boolean shadow, Integer priority, Boolean enabled) {}
    public record ReviewRequest(String reason) {}
    public record AssignRequest(String assignee) {}
    public record EscalateRequest(RiskAssessment.EscalationLevel level, String notes) {}

    private final RiskService risk;

    public RiskController(RiskService risk) {
        this.risk = risk;
    }

    @PutMapping("/risk-policies/{currency}")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_RISK"})
    public RiskPolicy configure(@PathVariable String merchantId, @PathVariable String currency,
                                @RequestBody PolicyRequest p, HttpServletRequest http) {
        return risk.configure(merchantId, currency, p.maxAmountMinor(), p.reviewAmountMinor(),
                p.velocityLimit(), p.windowSeconds(), p.maxExposureMinor(), actor(http));
    }

    @GetMapping("/risk-policies/{currency}")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_RISK", "OPS_FINANCE", "OPS_SUPPORT", "OPS_READ_ONLY"})
    public RiskPolicy policy(@PathVariable String merchantId, @PathVariable String currency) {
        return risk.policy(merchantId, currency);
    }

    @PutMapping("/risk-tier")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_RISK"})
    public RiskEvaluator.TierConfig configureTier(@PathVariable String merchantId, @RequestBody TierRequest request,
                                                  HttpServletRequest http) {
        return risk.configureTier(merchantId, request.tier(), request.amountMultiplierBps(),
                request.velocityMultiplierBps(), actor(http));
    }

    @GetMapping("/risk-tier")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_RISK", "OPS_FINANCE", "OPS_SUPPORT", "OPS_READ_ONLY"})
    public RiskEvaluator.TierConfig tier(@PathVariable String merchantId) {
        return risk.tier(merchantId);
    }

    @GetMapping("/risk-rules")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_RISK", "OPS_READ_ONLY"})
    public List<RiskRule> rules(@PathVariable String merchantId) {
        return risk.rules(merchantId);
    }

    @PostMapping("/risk-rules")
    @ResponseStatus(HttpStatus.CREATED)
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_RISK"})
    public RiskRule saveRule(@PathVariable String merchantId, @RequestBody RuleRequest r, HttpServletRequest http) {
        RiskRule rule = new RiskRule(UUID.randomUUID(), merchantId, r.name(), r.ruleType(), r.currency(),
                r.thresholdMinor(), r.velocityLimit(), r.windowSeconds(), r.values(), r.action(),
                r.shadow(), r.priority() == null ? 100 : r.priority(), r.enabled() == null || r.enabled(), null, null);
        return risk.saveRule(rule, actor(http));
    }

    @DeleteMapping("/risk-rules/{ruleId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_RISK"})
    public void deleteRule(@PathVariable String merchantId, @PathVariable UUID ruleId) {
        risk.deleteRule(merchantId, ruleId);
    }

    @GetMapping("/risk-assessments")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_RISK", "OPS_FINANCE", "OPS_SUPPORT", "OPS_READ_ONLY"})
    public List<RiskAssessment> list(@PathVariable String merchantId,
                                     @RequestParam(required = false) RiskAssessment.Status status,
                                     @RequestParam(defaultValue = "100") int limit) {
        return risk.list(merchantId, status, limit);
    }

    @GetMapping("/risk-assessments/{id}")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_RISK", "OPS_FINANCE", "OPS_SUPPORT", "OPS_READ_ONLY"})
    public RiskAssessment get(@PathVariable String merchantId, @PathVariable UUID id) {
        return risk.get(merchantId, id);
    }

    @GetMapping("/risk-assessments/{id}/explain")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_RISK", "OPS_FINANCE", "OPS_READ_ONLY"})
    public Map<String, Object> explain(@PathVariable String merchantId, @PathVariable UUID id) {
        return risk.get(merchantId, id).explanation();
    }

    @PostMapping("/risk-assessments/{id}/approve")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_RISK"})
    public RiskAssessment approve(@PathVariable String merchantId, @PathVariable UUID id,
                                  @RequestBody ReviewRequest request, HttpServletRequest http) {
        return risk.review(merchantId, id, true, request.reason(), actor(http));
    }

    @PostMapping("/risk-assessments/{id}/reject")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_RISK"})
    public RiskAssessment reject(@PathVariable String merchantId, @PathVariable UUID id,
                                 @RequestBody ReviewRequest request, HttpServletRequest http) {
        return risk.review(merchantId, id, false, request.reason(), actor(http));
    }

    @PostMapping("/risk-assessments/{id}/assign")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_RISK"})
    public RiskAssessment assign(@PathVariable String merchantId, @PathVariable UUID id,
                                 @RequestBody AssignRequest request, HttpServletRequest http) {
        return risk.assign(merchantId, id, request.assignee(), actor(http));
    }

    @PostMapping("/risk-assessments/{id}/escalate")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_RISK"})
    public RiskAssessment escalate(@PathVariable String merchantId, @PathVariable UUID id,
                                   @RequestBody EscalateRequest request, HttpServletRequest http) {
        return risk.escalate(merchantId, id, request.level(), request.notes(), actor(http));
    }

    @GetMapping("/risk-assessments/{id}/history")
    @OpsAccess(roles = {"OPS_ADMIN", "OPS_RISK", "OPS_FINANCE", "OPS_SUPPORT", "OPS_READ_ONLY"})
    public List<RiskStore.Event> history(@PathVariable String merchantId, @PathVariable UUID id) {
        return risk.history(merchantId, id);
    }

    private static String actor(HttpServletRequest http) {
        OperatorPrincipal principal = (OperatorPrincipal) http.getAttribute(OperatorPrincipal.REQUEST_ATTRIBUTE);
        return principal == null ? "unknown" : principal.actorId();
    }
}
