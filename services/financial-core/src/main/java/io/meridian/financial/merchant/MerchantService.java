package io.meridian.financial.merchant;

import io.meridian.financial.domain.DomainException;
import io.meridian.financial.identity.OpaqueTokens;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
public class MerchantService {
    public record IssuedKey(UUID id, String merchantId, String name, Merchant.Role role, String token) {}
    private static final Set<String> COUNTRIES = Set.of(Locale.getISOCountries());
    private final MerchantStore store;
    private final TransactionTemplate tx;
    private final OpaqueTokens tokens;

    public MerchantService(MerchantStore store, TransactionTemplate tx, OpaqueTokens tokens) {
        this.store = store;
        this.tx = tx;
        this.tokens = tokens;
    }

    public Merchant create(String id, String legalName, String country) {
        if (id == null || !id.matches("[A-Za-z0-9_-]{1,100}") || legalName == null
                || legalName.isBlank() || legalName.length() > 200 || country == null || !COUNTRIES.contains(country)) {
            throw new DomainException("invalid_merchant", "Valid merchant ID, legal name, and ISO country required", 400);
        }
        return tx.execute(t -> {
            if (!store.insert(id, legalName.strip(), country)) {
                throw new DomainException("merchant_exists", "Merchant already exists", 409);
            }
            store.audit(id, "CREATE", null, Merchant.Status.DRAFT, null);
            return get(id);
        });
    }

    public List<Merchant> list(Merchant.Status status,int limit) {
        if (limit<1 || limit>200) throw new DomainException("invalid_limit","Limit must be 1 through 200",400);
        return store.merchants(status,limit);
    }

    public Merchant get(String id) { return required(id, false); }
    public Optional<Merchant> find(String id) { return store.find(id, false); }

    public Merchant transition(String id, Merchant.Action action, String reason) {
        if (reason != null && reason.length() > 500) throw new DomainException("invalid_reason", "Reason exceeds limit", 400);
        return tx.execute(t -> {
            Merchant before = required(id, true);
            Merchant.Status next = before.transition(action);
            store.status(id, next);
            store.audit(id, action.name(), before.status(), next, reason);
            return get(id);
        });
    }

    public IssuedKey issue(String id, String name, Merchant.Role role) {
        if (name == null || name.isBlank() || name.length() > 100 || role == null) {
            throw new DomainException("invalid_api_key", "Key name and role required", 400);
        }
        return tx.execute(t -> {
            Merchant merchant = required(id, true);
            requireActive(merchant);
            String token = tokens.create("mdp_");
            var key = store.insertKey(UUID.randomUUID(), id, name.strip(), tokens.hash(token), role);
            return new IssuedKey(key.id(), id, key.name(), key.role(), token);
        });
    }

    public Merchant.Role authenticate(String merchantId, String token) {
        if (!tokens.valid("mdp_", token)) {
            throw new DomainException("unauthorized", "Valid merchant API key required", 401);
        }
        var key = store.activeKey(merchantId, tokens.hash(token)).orElseThrow(() ->
                new DomainException("unauthorized", "Valid merchant API key required", 401));
        requireActive(get(merchantId));
        return key.role();
    }

    public List<MerchantStore.ApiKey> keys(String id) { get(id); return store.keys(id); }
    public List<MerchantStore.Review> reviews(String id) { get(id); return store.reviews(id); }

    public void revoke(String id, UUID keyId) {
        get(id);
        if (!store.revoke(id, keyId)) throw new DomainException("api_key_not_found", "Key not found", 404);
    }

    public void requireActiveForUpdate(String merchantId) { requireActive(required(merchantId, true)); }

    public void requireActive(Merchant merchant) {
        if (merchant.status() != Merchant.Status.ACTIVE) throw new DomainException("merchant_inactive", "Merchant is not active", 403);
    }

    private Merchant required(String id, boolean lock) {
        return store.find(id, lock).orElseThrow(() -> new DomainException("merchant_not_found", "Merchant not found", 404));
    }

}
