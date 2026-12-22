package io.meridian.financial.routing;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

public final class ProviderRoute {
    private ProviderRoute() {}

    public enum Provider {
        CARD_SIMULATOR, BANK_SIMULATOR, WALLET_SIMULATOR;
        public boolean supports(String currency) {
            return switch (this) {
                case CARD_SIMULATOR -> true;
                case BANK_SIMULATOR -> Set.of("USD", "EUR", "GBP", "THB", "SGD", "JPY").contains(currency);
                case WALLET_SIMULATOR -> Set.of("USD", "EUR", "GBP", "THB", "SGD", "JPY", "AUD", "CAD").contains(currency);
            };
        }
    }

    public record Route(String merchantId, String currency, Provider provider, int revision, Instant updatedAt) {}
    public record Assignment(UUID paymentId, Provider provider, Integer routeRevision, Instant assignedAt) {}
    public record RoutingRule(UUID id, String merchantId, String currency, int priority,
                              long minAmountMinor, Long maxAmountMinor,
                              Provider primaryProvider, Provider fallbackProvider,
                              boolean enabled, Instant createdAt, Instant updatedAt) {}
    public record RouteAudit(UUID id, String merchantId, String currency, String action,
                             Provider previousProvider, Provider newProvider, Provider fallbackProvider,
                             Integer revision, String actor, Instant createdAt) {}
    public record Resolution(Provider primaryProvider, Provider fallbackProvider, Integer routeRevision) {}
}
