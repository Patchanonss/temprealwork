package io.meridian.merchant.approval;

import io.meridian.merchant.operator.Operator;
import io.meridian.merchant.operator.OperatorPrincipal;
import io.meridian.merchant.operator.OpsAccess;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/ops/v1/approvals")
public class ApprovalController {
    public record CreateRequest(String merchantId, ApprovalRequest.ActionType actionType, String resourceType,
                                String resourceId, Map<String, Object> payload, String reason) {}
    public record DecideRequest(String reason) {}

    private final ApprovalService approvals;

    public ApprovalController(ApprovalService approvals) {
        this.approvals = approvals;
    }

    @GetMapping
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_RISK, Operator.Role.OPS_FINANCE,
            Operator.Role.OPS_SUPPORT, Operator.Role.OPS_READ_ONLY})
    public List<ApprovalRequest> list(@RequestParam(required = false) ApprovalRequest.Status status,
                                      @RequestParam(required = false) String merchantId,
                                      @RequestParam(defaultValue = "100") int limit) {
        return approvals.list(status, merchantId, limit);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_RISK, Operator.Role.OPS_FINANCE, Operator.Role.OPS_SUPPORT})
    public ApprovalRequest create(@RequestBody CreateRequest request, HttpServletRequest http) {
        OperatorPrincipal actor = (OperatorPrincipal) http.getAttribute(OperatorPrincipal.REQUEST_ATTRIBUTE);
        return approvals.request(request.merchantId(), request.actionType(), request.resourceType(),
                request.resourceId(), request.payload(), request.reason(), actor);
    }

    @PostMapping("/{approvalId}/approve")
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_RISK, Operator.Role.OPS_FINANCE})
    public ApprovalRequest approve(@PathVariable UUID approvalId, @RequestBody DecideRequest request, HttpServletRequest http) {
        OperatorPrincipal actor = (OperatorPrincipal) http.getAttribute(OperatorPrincipal.REQUEST_ATTRIBUTE);
        return approvals.decide(approvalId, true, request.reason(), actor);
    }

    @PostMapping("/{approvalId}/reject")
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_RISK, Operator.Role.OPS_FINANCE})
    public ApprovalRequest reject(@PathVariable UUID approvalId, @RequestBody DecideRequest request, HttpServletRequest http) {
        OperatorPrincipal actor = (OperatorPrincipal) http.getAttribute(OperatorPrincipal.REQUEST_ATTRIBUTE);
        return approvals.decide(approvalId, false, request.reason(), actor);
    }
}
