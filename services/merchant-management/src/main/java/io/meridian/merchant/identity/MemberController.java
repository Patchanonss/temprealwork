package io.meridian.merchant.identity;

import io.meridian.merchant.merchant.Merchant;
import io.meridian.merchant.operator.Operator;
import io.meridian.merchant.operator.OperatorPrincipal;
import io.meridian.merchant.operator.OpsAccess;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/ops/v1/merchants/{merchantId}")
public class MemberController {
    public record InviteRequest(String email, String displayName, Merchant.Role role) {}
    public record RoleRequest(Merchant.Role role) {}
    private final IdentityService identity;

    public MemberController(IdentityService identity) {
        this.identity = identity;
    }

    @PostMapping("/members")
    @ResponseStatus(HttpStatus.CREATED)
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_SUPPORT})
    public IdentityService.Invitation invite(@PathVariable String merchantId, @RequestBody InviteRequest request,
                                             HttpServletRequest http) {
        return identity.invite(merchantId, request.email(), request.displayName(), request.role(), actor(http));
    }

    @GetMapping("/members")
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_RISK, Operator.Role.OPS_SUPPORT, Operator.Role.OPS_READ_ONLY})
    public List<Member> members(@PathVariable String merchantId) {
        return identity.members(merchantId);
    }

    @PostMapping("/members/{memberId}/invite-challenges")
    @ResponseStatus(HttpStatus.CREATED)
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_SUPPORT})
    public IdentityService.ChallengeToken inviteChallenge(@PathVariable String merchantId, @PathVariable UUID memberId) {
        return identity.challenge(merchantId, memberId, Member.Purpose.INVITE);
    }

    @PostMapping("/members/{memberId}/login-challenges")
    @ResponseStatus(HttpStatus.CREATED)
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_SUPPORT})
    public IdentityService.ChallengeToken loginChallenge(@PathVariable String merchantId, @PathVariable UUID memberId) {
        return identity.challenge(merchantId, memberId, Member.Purpose.LOGIN);
    }

    @PatchMapping("/members/{memberId}/role")
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_SUPPORT})
    public Member role(@PathVariable String merchantId, @PathVariable UUID memberId, @RequestBody RoleRequest request,
                       HttpServletRequest http) {
        return identity.changeRole(merchantId, memberId, request.role(), actor(http));
    }

    @DeleteMapping("/members/{memberId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_SUPPORT})
    public void revoke(@PathVariable String merchantId, @PathVariable UUID memberId, HttpServletRequest http) {
        identity.revoke(merchantId, memberId, actor(http));
    }

    @GetMapping("/members/{memberId}/audit")
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_RISK, Operator.Role.OPS_SUPPORT, Operator.Role.OPS_READ_ONLY})
    public List<IdentityStore.Audit> audit(@PathVariable String merchantId, @PathVariable UUID memberId) {
        return identity.audit(merchantId, memberId);
    }

    @GetMapping("/sessions")
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_RISK, Operator.Role.OPS_SUPPORT, Operator.Role.OPS_READ_ONLY})
    public List<IdentityStore.ActiveSessionView> activeSessions(@PathVariable String merchantId) {
        return identity.activeSessions(merchantId);
    }

    @DeleteMapping("/sessions/{sessionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_SUPPORT})
    public void revokeSession(@PathVariable String merchantId, @PathVariable UUID sessionId, HttpServletRequest http) {
        identity.revokeSession(merchantId, sessionId, actor(http));
    }

    private static OperatorPrincipal actor(HttpServletRequest http) {
        return (OperatorPrincipal) http.getAttribute(OperatorPrincipal.REQUEST_ATTRIBUTE);
    }
}
