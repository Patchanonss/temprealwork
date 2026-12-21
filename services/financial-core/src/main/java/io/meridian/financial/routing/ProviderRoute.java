package io.meridian.financial.routing;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

public final class ProviderRoute {
    private ProviderRoute() {}

    public enum Provider {
        CARD_SIMULATOR, BANK_SIMULATOR;
        public boolean supports(String currency) {
            return this==CARD_SIMULATOR || Set.of("USD","EUR","GBP","THB","SGD","JPY").contains(currency);
        }
    }
    public record Route(String merchantId,String currency,Provider provider,int revision,Instant updatedAt) {}
    public record Assignment(UUID paymentId,Provider provider,Integer routeRevision,Instant assignedAt) {}
}
