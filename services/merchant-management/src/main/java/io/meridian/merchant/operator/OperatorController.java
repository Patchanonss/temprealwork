package io.meridian.merchant.operator;

import io.meridian.merchant.domain.DomainException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/ops/v1/operators")
public class OperatorController {
    public record LoginRequest(String email, String password) {}
    public record CreateOperatorRequest(String email, String displayName, Operator.Role role, String password) {}
    public record RoleRequest(Operator.Role role) {}

    private final OperatorService operators;

    public OperatorController(OperatorService operators) {
        this.operators = operators;
    }

    @PostMapping("/sessions")
    @ResponseStatus(HttpStatus.CREATED)
    public OperatorService.SessionToken login(@RequestBody LoginRequest request) {
        return operators.login(request.email(), request.password());
    }

    @DeleteMapping("/sessions/current")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@RequestHeader(value = "Authorization", required = false) String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            throw new DomainException("unauthorized", "Valid operator session required", 401);
        }
        operators.logout(authorization.substring(7));
    }

    @GetMapping
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_RISK, Operator.Role.OPS_READ_ONLY})
    public List<Operator> list() {
        return operators.list();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN})
    public Operator create(@RequestBody CreateOperatorRequest request, HttpServletRequest http) {
        OperatorPrincipal actor = (OperatorPrincipal) http.getAttribute(OperatorPrincipal.REQUEST_ATTRIBUTE);
        return operators.create(request.email(), request.displayName(), request.role(), request.password(), actor.actorId());
    }

    @GetMapping("/{operatorId}")
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_READ_ONLY})
    public Operator get(@PathVariable UUID operatorId) {
        return operators.get(operatorId);
    }

    @PatchMapping("/{operatorId}/role")
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN})
    public Operator changeRole(@PathVariable UUID operatorId, @RequestBody RoleRequest request, HttpServletRequest http) {
        OperatorPrincipal actor = (OperatorPrincipal) http.getAttribute(OperatorPrincipal.REQUEST_ATTRIBUTE);
        return operators.changeRole(operatorId, request.role(), actor.actorId());
    }

    @PostMapping("/{operatorId}/deactivate")
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN})
    public Operator deactivate(@PathVariable UUID operatorId, HttpServletRequest http) {
        OperatorPrincipal actor = (OperatorPrincipal) http.getAttribute(OperatorPrincipal.REQUEST_ATTRIBUTE);
        return operators.deactivate(operatorId, actor.actorId());
    }

    @GetMapping("/{operatorId}/audit")
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_READ_ONLY})
    public List<OperatorStore.Audit> audit(@PathVariable UUID operatorId) {
        return operators.audit(operatorId);
    }
}
