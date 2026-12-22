package io.meridian.merchant.merchant;

import io.meridian.merchant.domain.DomainException;
import io.meridian.merchant.domain.OpaqueTokens;
import io.meridian.merchant.identity.SharedAuthCache;
import io.meridian.merchant.kyc.KycService;
import io.meridian.merchant.operator.OperatorPrincipal;
import io.meridian.merchant.outbox.OutboxStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.*;

@Service
public class MerchantService {
    public record IssuedKey(UUID id, String merchantId, String name, Merchant.Role role,
                            List<String> scopes, String token) {}
    public record RotatedKey(IssuedKey newKey, UUID previousKeyId, Instant graceExpiresAt) {}

    private static final Set<String> COUNTRIES = Set.of(Locale.getISOCountries());
    private final MerchantStore store;
    private final KycService kyc;
    private final OutboxStore outbox;
    private final SharedAuthCache authCache;
    private final TransactionTemplate tx;
    private final OpaqueTokens tokens;
    private final int defaultGraceSeconds;

    public MerchantService(MerchantStore store, KycService kyc, OutboxStore outbox, SharedAuthCache authCache,
                           TransactionTemplate tx, OpaqueTokens tokens,
                           @Value("${meridian.api-key-default-grace-seconds:3600}") int defaultGraceSeconds) {
        this.store = store;
        this.kyc = kyc;
        this.outbox = outbox;
        this.authCache = authCache;
        this.tx = tx;
        this.tokens = tokens;
        this.defaultGraceSeconds = defaultGraceSeconds;
    }

    public Merchant create(String id, String legalName, String country, Merchant.RiskTier riskTier,
                           String taxId, Boolean kycEnforcementOverride, OperatorPrincipal actor) {
        if (id == null || !id.matches("[A-Za-z0-9_-]{1,100}") || legalName == null
                || legalName.isBlank() || legalName.length() > 200 || country == null || !COUNTRIES.contains(country)) {
            throw new DomainException("invalid_merchant", "Valid merchant ID, legal name, and ISO country required", 400);
        }
        Merchant.RiskTier tier = riskTier == null ? Merchant.RiskTier.STANDARD : riskTier;
        String cleanTaxId = taxId == null || taxId.isBlank() ? null : taxId.strip();
        return tx.execute(t -> {
            if (!store.insert(id, legalName.strip(), country, tier, cleanTaxId, kycEnforcementOverride)) {
                throw new DomainException("merchant_exists", "Merchant already exists", 409);
            }
            store.audit(id, "CREATE", null, Merchant.Status.DRAFT, null, actor.actorId(), actor.role().name());
            Merchant created = get(id);
            emitMerchantEvent(created, null, "merchant.created", null, actor);
            return created;
        });
    }

    public List<Merchant> list(Merchant.Status status, int limit) {
        if (limit < 1 || limit > 200) throw new DomainException("invalid_limit", "Limit must be 1 through 200", 400);
        return store.merchants(status, limit);
    }

    public Merchant get(String id) { return required(id, false); }
    public Optional<Merchant> find(String id) { return store.find(id, false); }

    public Merchant transition(String id, Merchant.Action action, String reason, OperatorPrincipal actor) {
        if (reason != null && reason.length() > 500) throw new DomainException("invalid_reason", "Reason exceeds limit", 400);
        Merchant updated = tx.execute(t -> {
            Merchant before = required(id, true);
            if (action == Merchant.Action.APPROVE) {
                kyc.assertCanApprove(before);
            }
            Merchant.Status next = before.transition(action);
            store.status(id, next);
            store.audit(id, action.name(), before.status(), next, reason, actor.actorId(), actor.role().name());
            Merchant current = get(id);
            String eventType = switch (action) {
                case SUBMIT -> "merchant.submitted";
                case APPROVE -> "merchant.approved";
                case REJECT -> "merchant.rejected";
                case SUSPEND -> "merchant.suspended";
                case RESUME -> "merchant.resumed";
            };
            emitMerchantEvent(current, before.status().name(), eventType, reason, actor);
            return current;
        });
        authCache.bumpVersion(id);
        return updated;
    }

    public Merchant updateProfile(String id, Merchant.RiskTier riskTier, String taxId, Boolean kycOverride,
                                  String reason, OperatorPrincipal actor) {
        return tx.execute(t -> {
            Merchant current = required(id, true);
            if (riskTier != null) store.updateRiskTier(id, riskTier);
            if (taxId != null) store.updateTaxId(id, taxId.isBlank() ? null : taxId.strip());
            if (kycOverride != null) store.updateKycOverride(id, kycOverride);
            Merchant updated = get(id);
            if (riskTier != null && riskTier != current.riskTier()) {
                store.audit(id, "TIER_UPDATED", current.status(), updated.status(),
                        reason == null ? riskTier.name() : reason, actor.actorId(), actor.role().name());
                emitMerchantEvent(updated, current.status().name(), "merchant.tier_updated", reason, actor);
            }
            return updated;
        });
    }

    public IssuedKey issue(String id, String name, Merchant.Role role, List<String> requestedScopes, OperatorPrincipal actor) {
        if (name == null || name.isBlank() || name.length() > 100 || role == null) {
            throw new DomainException("invalid_api_key", "Key name and role required", 400);
        }
        List<String> scopes = normalizeScopes(role, requestedScopes);
        return tx.execute(t -> {
            Merchant merchant = required(id, true);
            requireActive(merchant);
            String token = tokens.create("mdp_");
            var key = store.insertKey(UUID.randomUUID(), id, name.strip(), tokens.hash(token), role, scopes);
            outbox.append(id, "merchant.api_key_issued", "API_KEY", key.id().toString(),
                    actor.actorId(), actor.role().name(), Map.of("keyId", key.id().toString(), "role", role.name()));
            return new IssuedKey(key.id(), id, key.name(), key.role(), key.scopes(), token);
        });
    }

    public RotatedKey rotateKey(String id, UUID previousKeyId, Integer graceSeconds, OperatorPrincipal actor) {
        int grace = graceSeconds == null ? defaultGraceSeconds : graceSeconds;
        if (grace < 0 || grace > 604800) {
            throw new DomainException("invalid_grace_window", "Grace window must be 0 through 604800 seconds", 400);
        }
        RotatedKey rotated = tx.execute(t -> {
            Merchant merchant = required(id, true);
            requireActive(merchant);
            MerchantStore.ApiKey previous = store.findKey(id, previousKeyId, true)
                    .orElseThrow(() -> new DomainException("api_key_not_found", "Key not found", 404));
            if (previous.revokedAt() != null) {
                throw new DomainException("api_key_revoked", "Cannot rotate a revoked key", 409);
            }
            String token = tokens.create("mdp_");
            String nextName = previous.name().length() > 92 ? previous.name().substring(0, 92) + "-rot" : previous.name() + "-rotated";
            MerchantStore.ApiKey replacement = store.insertKey(
                    UUID.randomUUID(), id, nextName, tokens.hash(token), previous.role(), previous.scopes());
            Instant graceExpires = Instant.now().plusSeconds(grace);
            store.markRotated(previous.id(), replacement.id(), graceExpires);
            outbox.append(id, "merchant.api_key_rotated", "API_KEY", replacement.id().toString(),
                    actor.actorId(), actor.role().name(), Map.of(
                            "keyId", replacement.id().toString(),
                            "previousKeyId", previous.id().toString()));
            return new RotatedKey(
                    new IssuedKey(replacement.id(), id, replacement.name(), replacement.role(), replacement.scopes(), token),
                    previous.id(), graceExpires);
        });
        authCache.bumpVersion(id);
        return rotated;
    }

    public MerchantStore.ApiKey authenticateKey(String merchantId, String token) {
        if (!tokens.valid("mdp_", token)) {
            throw new DomainException("unauthorized", "Valid merchant API key required", 401);
        }
        var key = store.activeKey(merchantId, tokens.hash(token)).orElseThrow(() ->
                new DomainException("unauthorized", "Valid merchant API key required", 401));
        requireActive(get(merchantId));
        return key;
    }

    public List<MerchantStore.ApiKey> keys(String id) { get(id); return store.keys(id); }
    public List<MerchantStore.Review> reviews(String id) { get(id); return store.reviews(id); }

    public void revoke(String id, UUID keyId, OperatorPrincipal actor) {
        get(id);
        tx.executeWithoutResult(t -> {
            if (!store.revoke(id, keyId)) throw new DomainException("api_key_not_found", "Key not found", 404);
            outbox.append(id, "merchant.api_key_revoked", "API_KEY", keyId.toString(),
                    actor.actorId(), actor.role().name(), Map.of("keyId", keyId.toString()));
        });
        authCache.bumpVersion(id);
    }

    public void requireActiveForUpdate(String merchantId) { requireActive(required(merchantId, true)); }

    public void requireActive(Merchant merchant) {
        if (merchant.status() != Merchant.Status.ACTIVE) {
            throw new DomainException("merchant_inactive", "Merchant is not active", 403);
        }
    }

    private Merchant required(String id, boolean lock) {
        return store.find(id, lock).orElseThrow(() -> new DomainException("merchant_not_found", "Merchant not found", 404));
    }

    private void emitMerchantEvent(Merchant merchant, String previousStatus, String eventType,
                                   String reason, OperatorPrincipal actor) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("legalName", merchant.legalName());
        data.put("country", merchant.country());
        data.put("status", merchant.status().name());
        data.put("previousStatus", previousStatus);
        data.put("riskTier", merchant.riskTier().name());
        if (reason != null) data.put("reason", reason);
        outbox.append(merchant.merchantId(), eventType, "MERCHANT", merchant.merchantId(),
                actor.actorId(), actor.role().name(), data);
    }

    private static List<String> normalizeScopes(Merchant.Role role, List<String> requested) {
        if (requested == null || requested.isEmpty()) return Merchant.defaultScopes(role);
        List<String> valid = requested.stream()
                .filter(Objects::nonNull)
                .map(s -> s.strip().toLowerCase(Locale.ROOT))
                .filter(s -> s.matches("[a-z]+:[a-z]+"))
                .distinct()
                .toList();
        if (valid.isEmpty()) {
            throw new DomainException("invalid_scopes", "At least one valid scope (domain:action) required", 400);
        }
        if (role == Merchant.Role.READ_ONLY && valid.stream().anyMatch(s -> s.endsWith(":write") || s.endsWith(":manage"))) {
            throw new DomainException("invalid_scopes", "READ_ONLY keys cannot grant write or manage scopes", 400);
        }
        return valid;
    }
}
