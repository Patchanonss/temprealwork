package io.meridian.financial.merchant;

import io.meridian.financial.domain.DomainException;
import io.meridian.financial.integration.MerchantClient;
import org.springframework.stereotype.Service;

import java.util.Optional;

@Service
public class MerchantService {
    private final MerchantClient client;
    private final MerchantStore projection;

    public MerchantService(MerchantClient client, MerchantStore projection) {
        this.client = client;
        this.projection = projection;
    }

    public Merchant get(String id) {
        return find(id).orElseThrow(() -> new DomainException("merchant_not_found", "Merchant not found", 404));
    }

    public Optional<Merchant> find(String id) {
        return client.find(id);
    }

    public Merchant.Role authenticate(String merchantId, String token) {
        MerchantClient.IntrospectResult result = client.introspect(merchantId, token);
        if (!result.active() || result.merchantStatus() != Merchant.Status.ACTIVE) {
            throw new DomainException("merchant_inactive", "Merchant is not active", 403);
        }
        return result.role();
    }

    public void requireActiveForUpdate(String merchantId) {
        Merchant remote = get(merchantId);
        requireActive(remote);
        // Lock the local read-model projection row to preserve transaction ordering for money movements.
        projection.find(merchantId, true);
    }

    public void requireActive(Merchant merchant) {
        if (merchant.status() != Merchant.Status.ACTIVE) {
            throw new DomainException("merchant_inactive", "Merchant is not active", 403);
        }
    }
}
