package io.meridian.merchant.identity;

import io.meridian.merchant.domain.DomainException;
import io.meridian.merchant.domain.OpaqueTokens;
import io.meridian.merchant.merchant.Merchant;
import io.meridian.merchant.merchant.MerchantService;
import io.meridian.merchant.operator.OperatorPrincipal;
import io.meridian.merchant.outbox.OutboxStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Service
public class IdentityService {
    public record Invitation(Member member, String challengeToken, Instant expiresAt) {}
    public record ChallengeToken(String challengeToken, Instant expiresAt) {}
    public record SessionToken(String token, UUID sessionId, String merchantId, UUID memberId,
                               Merchant.Role role, Instant expiresAt) {}

    private final IdentityStore store;
    private final MerchantService merchants;
    private final OpaqueTokens tokens;
    private final OutboxStore outbox;
    private final SharedAuthCache authCache;
    private final TransactionTemplate tx;
    private final int challengeTtl;
    private final int sessionTtl;

    public IdentityService(IdentityStore store, MerchantService merchants, OpaqueTokens tokens,
                           OutboxStore outbox, SharedAuthCache authCache, TransactionTemplate tx,
                           @Value("${meridian.challenge-ttl-seconds:600}") int challengeTtl,
                           @Value("${meridian.session-ttl-seconds:3600}") int sessionTtl) {
        if (challengeTtl <= 0 || sessionTtl <= 0) throw new IllegalArgumentException("Credential TTL must be positive");
        this.store = store;
        this.merchants = merchants;
        this.tokens = tokens;
        this.outbox = outbox;
        this.authCache = authCache;
        this.tx = tx;
        this.challengeTtl = challengeTtl;
        this.sessionTtl = sessionTtl;
    }

    public Invitation invite(String merchant, String email, String displayName, Merchant.Role role, OperatorPrincipal actor) {
        String normalized = normalizeEmail(email);
        if (displayName == null || displayName.isBlank() || displayName.length() > 120 || role == null) {
            throw new DomainException("invalid_member", "Display name and role required", 400);
        }
        return tx.execute(t -> {
            merchants.requireActiveForUpdate(merchant);
            UUID user = store.user(normalized, displayName.strip());
            Member member = store.insertMember(merchant, user, role)
                    .orElseThrow(() -> new DomainException("member_exists", "Member already exists", 409));
            store.audit(member.id(), "INVITED", null, role, actor.actorId());
            ChallengeToken challenge = issue(member, Member.Purpose.INVITE);
            outbox.append(merchant, "merchant.member_invited", "MEMBER", member.id().toString(),
                    actor.actorId(), actor.role().name(), Map.of("memberId", member.id().toString(), "role", role.name()));
            return new Invitation(member, challenge.challengeToken(), challenge.expiresAt());
        });
    }

    public ChallengeToken challenge(String merchant, UUID memberId, Member.Purpose purpose) {
        return tx.execute(t -> {
            merchants.requireActiveForUpdate(merchant);
            Member member = required(merchant, memberId, true);
            member.require(purpose);
            return issue(member, purpose);
        });
    }

    public SessionToken exchange(String token, String userAgent, String ipAddress) {
        if (!tokens.valid("mdc_", token)) throw unauthorized();
        String hash = tokens.hash(token);
        return tx.execute(t -> {
            IdentityStore.Challenge reference = store.findChallenge(hash, false).orElseThrow(IdentityService::unauthorized);
            Member current = store.member(reference.memberId(), false).orElseThrow(IdentityService::unauthorized);
            merchants.requireActiveForUpdate(current.merchantId());
            Member member = required(current.merchantId(), current.id(), true);
            IdentityStore.Challenge challenge = store.findChallenge(hash, true).orElseThrow(IdentityService::unauthorized);
            member.require(challenge.purpose());
            store.consume(challenge.id());
            if (challenge.purpose() == Member.Purpose.INVITE) {
                store.status(member.id(), Member.Status.ACTIVE);
                store.audit(member.id(), "ACTIVATED", member.role(), member.role(), member.email());
                outbox.append(member.merchantId(), "merchant.member_activated", "MEMBER", member.id().toString(),
                        member.email(), member.role().name(), Map.of("memberId", member.id().toString()));
            }
            String sessionToken = tokens.create("mds_");
            IdentityStore.Session session = store.session(member.id(), tokens.hash(sessionToken), sessionTtl, userAgent, ipAddress);
            return new SessionToken(sessionToken, session.id(), member.merchantId(), member.id(), member.role(), session.expiresAt());
        });
    }

    public Member authenticateMember(String merchant, String token) {
        if (!tokens.valid("mds_", token)) throw unauthorized();
        Member member = store.authenticate(merchant, tokens.hash(token)).orElseThrow(IdentityService::unauthorized);
        merchants.requireActive(merchants.get(merchant));
        return member;
    }

    public void logout(String token) {
        if (!tokens.valid("mds_", token)) throw unauthorized();
        String merchantId = store.revokeSession(tokens.hash(token)).orElseThrow(IdentityService::unauthorized);
        authCache.bumpVersion(merchantId);
    }

    public List<IdentityStore.ActiveSessionView> activeSessions(String merchant) {
        merchants.get(merchant);
        return store.activeSessions(merchant);
    }

    public void revokeSession(String merchant, UUID sessionId, OperatorPrincipal actor) {
        merchants.get(merchant);
        tx.executeWithoutResult(t -> {
            if (!store.revokeSessionById(merchant, sessionId)) {
                throw new DomainException("session_not_found", "Session not found", 404);
            }
            outbox.append(merchant, "merchant.session_revoked", "SESSION", sessionId.toString(),
                    actor.actorId(), actor.role().name(), Map.of("sessionId", sessionId.toString()));
        });
        authCache.bumpVersion(merchant);
    }

    public List<Member> members(String merchant) {
        merchants.get(merchant);
        return store.members(merchant);
    }

    public Member changeRole(String merchant, UUID id, Merchant.Role role, OperatorPrincipal actor) {
        if (role == null) throw new DomainException("invalid_role", "Role required", 400);
        Member updated = tx.execute(t -> {
            Member current = required(merchant, id, true);
            if (current.status() == Member.Status.REVOKED) {
                throw new DomainException("invalid_member_status", "Member is revoked", 409);
            }
            if (current.role() == role) return current;
            store.role(id, role);
            store.audit(id, "ROLE_CHANGED", current.role(), role, actor.actorId());
            outbox.append(merchant, "merchant.member_role_changed", "MEMBER", id.toString(),
                    actor.actorId(), actor.role().name(), Map.of("memberId", id.toString(), "role", role.name()));
            return required(merchant, id, false);
        });
        authCache.bumpVersion(merchant);
        return updated;
    }

    public void revoke(String merchant, UUID id, OperatorPrincipal actor) {
        boolean changed = Boolean.TRUE.equals(tx.execute(t -> {
            Member member = required(merchant, id, true);
            if (member.status() != Member.Status.REVOKED) {
                store.status(id, Member.Status.REVOKED);
                store.revokeCredentials(id);
                store.audit(id, "REVOKED", member.role(), null, actor.actorId());
                outbox.append(merchant, "merchant.member_revoked", "MEMBER", id.toString(),
                        actor.actorId(), actor.role().name(), Map.of("memberId", id.toString()));
                return true;
            }
            return false;
        }));
        if (changed) authCache.bumpVersion(merchant);
    }

    public List<IdentityStore.Audit> audit(String merchant, UUID id) {
        required(merchant, id, false);
        return store.audit(id);
    }

    private ChallengeToken issue(Member member, Member.Purpose purpose) {
        String token = tokens.create("mdc_");
        IdentityStore.Challenge challenge = store.challenge(member.id(), tokens.hash(token), purpose, challengeTtl);
        return new ChallengeToken(token, challenge.expiresAt());
    }

    private Member required(String merchant, UUID id, boolean lock) {
        return store.member(id, lock).filter(m -> m.merchantId().equals(merchant))
                .orElseThrow(() -> new DomainException("member_not_found", "Member not found", 404));
    }

    private static String normalizeEmail(String value) {
        if (value == null) throw new DomainException("invalid_email", "Email required", 400);
        String email = value.strip().toLowerCase(Locale.ROOT);
        if (email.length() > 254 || !email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")) {
            throw new DomainException("invalid_email", "Valid email required", 400);
        }
        return email;
    }

    private static DomainException unauthorized() {
        return new DomainException("unauthorized", "Invalid or expired credential", 401);
    }
}
