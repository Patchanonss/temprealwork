package io.meridian.financial.identity;

import io.meridian.financial.merchant.Merchant;
import io.meridian.financial.merchant.OpsAccess;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@OpsAccess
@RequestMapping("/ops/v1/merchants/{merchantId}/members")
public class MemberController {
    public record InviteRequest(String email,String displayName,Merchant.Role role) {}
    public record RoleRequest(Merchant.Role role) {}
    private final IdentityService identity;

    public MemberController(IdentityService identity) { this.identity=identity; }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public IdentityService.Invitation invite(@PathVariable String merchantId,@RequestBody InviteRequest request) {
        return identity.invite(merchantId,request.email(),request.displayName(),request.role());
    }

    @GetMapping
    public List<Member> members(@PathVariable String merchantId) {
        return identity.members(merchantId);
    }

    @PostMapping("/{memberId}/invite-challenges")
    @ResponseStatus(HttpStatus.CREATED)
    public IdentityService.ChallengeToken inviteChallenge(@PathVariable String merchantId,@PathVariable UUID memberId) {
        return identity.challenge(merchantId,memberId,Member.Purpose.INVITE);
    }

    @PostMapping("/{memberId}/login-challenges")
    @ResponseStatus(HttpStatus.CREATED)
    public IdentityService.ChallengeToken loginChallenge(@PathVariable String merchantId,@PathVariable UUID memberId) {
        return identity.challenge(merchantId,memberId,Member.Purpose.LOGIN);
    }

    @PatchMapping("/{memberId}/role")
    public Member role(@PathVariable String merchantId,@PathVariable UUID memberId,@RequestBody RoleRequest request) {
        return identity.changeRole(merchantId,memberId,request.role());
    }

    @DeleteMapping("/{memberId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@PathVariable String merchantId,@PathVariable UUID memberId) {
        identity.revoke(merchantId,memberId);
    }

    @GetMapping("/{memberId}/audit")
    public List<IdentityStore.Audit> audit(@PathVariable String merchantId,@PathVariable UUID memberId) {
        return identity.audit(merchantId,memberId);
    }
}
