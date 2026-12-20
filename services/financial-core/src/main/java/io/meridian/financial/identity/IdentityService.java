package io.meridian.financial.identity;

import io.meridian.financial.domain.DomainException;
import io.meridian.financial.merchant.Merchant;
import io.meridian.financial.merchant.MerchantService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
public class IdentityService {
    public record Invitation(Member member,String challengeToken,Instant expiresAt) {}
    public record ChallengeToken(String challengeToken,Instant expiresAt) {}
    public record SessionToken(String token,String merchantId,UUID memberId,Merchant.Role role,Instant expiresAt) {}

    private final IdentityStore store;
    private final MerchantService merchants;
    private final OpaqueTokens tokens;
    private final TransactionTemplate tx;
    private final int challengeTtl;
    private final int sessionTtl;

    public IdentityService(IdentityStore store,MerchantService merchants,OpaqueTokens tokens,TransactionTemplate tx,
                           @Value("${meridian.challenge-ttl-seconds:600}") int challengeTtl,
                           @Value("${meridian.session-ttl-seconds:3600}") int sessionTtl) {
        if (challengeTtl<=0 || sessionTtl<=0) throw new IllegalArgumentException("Credential TTL must be positive");
        this.store=store;
        this.merchants=merchants;
        this.tokens=tokens;
        this.tx=tx;
        this.challengeTtl=challengeTtl;
        this.sessionTtl=sessionTtl;
    }

    public Invitation invite(String merchant,String email,String displayName,Merchant.Role role) {
        String normalized=normalizeEmail(email);
        if (displayName==null || displayName.isBlank() || displayName.length()>120 || role==null) {
            throw new DomainException("invalid_member","Display name and role required",400);
        }
        return tx.execute(t->{
            merchants.requireActiveForUpdate(merchant);
            UUID user=store.user(normalized,displayName.strip());
            Member member=store.insertMember(merchant,user,role).orElseThrow(()->new DomainException("member_exists","Member already exists",409));
            store.audit(member.id(),"INVITED",null,role);
            ChallengeToken challenge=issue(member,Member.Purpose.INVITE);
            return new Invitation(member,challenge.challengeToken(),challenge.expiresAt());
        });
    }

    public ChallengeToken challenge(String merchant,UUID memberId,Member.Purpose purpose) {
        return tx.execute(t->{
            merchants.requireActiveForUpdate(merchant);
            Member member=required(merchant,memberId,true);
            member.require(purpose);
            return issue(member,purpose);
        });
    }

    public SessionToken exchange(String token) {
        if (!tokens.valid("mdc_",token)) throw unauthorized();
        String hash=tokens.hash(token);
        return tx.execute(t->{
            // Identify the membership, then lock in the same order as challenge issuance.
            IdentityStore.Challenge reference=store.findChallenge(hash,false).orElseThrow(IdentityService::unauthorized);
            Member current=store.member(reference.memberId(),false).orElseThrow(IdentityService::unauthorized);
            merchants.requireActiveForUpdate(current.merchantId());
            Member member=required(current.merchantId(),current.id(),true);
            IdentityStore.Challenge challenge=store.findChallenge(hash,true).orElseThrow(IdentityService::unauthorized);
            member.require(challenge.purpose());
            store.consume(challenge.id());
            if (challenge.purpose()==Member.Purpose.INVITE) {
                store.status(member.id(),Member.Status.ACTIVE);
                store.audit(member.id(),"ACTIVATED",member.role(),member.role());
            }
            String sessionToken=tokens.create("mds_");
            IdentityStore.Session session=store.session(member.id(),tokens.hash(sessionToken),sessionTtl);
            return new SessionToken(sessionToken,member.merchantId(),member.id(),member.role(),session.expiresAt());
        });
    }

    public Merchant.Role authenticate(String merchant,String token) {
        if (!tokens.valid("mds_",token)) throw unauthorized();
        Member member=store.authenticate(merchant,tokens.hash(token)).orElseThrow(IdentityService::unauthorized);
        merchants.requireActive(merchants.get(merchant));
        return member.role();
    }

    public void logout(String token) {
        if (!tokens.valid("mds_",token) || !store.revokeSession(tokens.hash(token))) throw unauthorized();
    }

    public List<Member> members(String merchant) {
        merchants.get(merchant);
        return store.members(merchant);
    }

    public Member changeRole(String merchant,UUID id,Merchant.Role role) {
        if (role==null) throw new DomainException("invalid_role","Role required",400);
        return tx.execute(t->{
            Member current=required(merchant,id,true);
            if (current.status()==Member.Status.REVOKED) throw new DomainException("invalid_member_status","Member is revoked",409);
            if (current.role()==role) return current;
            store.role(id,role);
            store.audit(id,"ROLE_CHANGED",current.role(),role);
            return required(merchant,id,false);
        });
    }

    public void revoke(String merchant,UUID id) {
        tx.executeWithoutResult(t->{
            Member member=required(merchant,id,true);
            if (member.status()!=Member.Status.REVOKED) {
                store.status(id,Member.Status.REVOKED);
                store.revokeCredentials(id);
                store.audit(id,"REVOKED",member.role(),null);
            }
        });
    }

    public List<IdentityStore.Audit> audit(String merchant,UUID id) {
        required(merchant,id,false);
        return store.audit(id);
    }

    private ChallengeToken issue(Member member,Member.Purpose purpose) {
        String token=tokens.create("mdc_");
        IdentityStore.Challenge challenge=store.challenge(member.id(),tokens.hash(token),purpose,challengeTtl);
        return new ChallengeToken(token,challenge.expiresAt());
    }

    private Member required(String merchant,UUID id,boolean lock) {
        return store.member(id,lock).filter(m->m.merchantId().equals(merchant)).orElseThrow(()->
                new DomainException("member_not_found","Member not found",404));
    }

    private String normalizeEmail(String value) {
        if (value==null) throw new DomainException("invalid_email","Email required",400);
        String email=value.strip().toLowerCase(Locale.ROOT);
        if (email.length()>254 || !email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")) {
            throw new DomainException("invalid_email","Valid email required",400);
        }
        return email;
    }

    private static DomainException unauthorized() {
        return new DomainException("unauthorized","Invalid or expired credential",401);
    }
}
