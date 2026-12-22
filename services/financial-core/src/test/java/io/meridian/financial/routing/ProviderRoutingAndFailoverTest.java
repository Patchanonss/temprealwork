package io.meridian.financial.routing;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ProviderRoutingAndFailoverTest {
    @Test
    void providerCurrencySupportMatchesDocumentedMatrix() {
        assertTrue(ProviderRoute.Provider.CARD_SIMULATOR.supports("USD"));
        assertTrue(ProviderRoute.Provider.CARD_SIMULATOR.supports("BRL"));
        assertTrue(ProviderRoute.Provider.BANK_SIMULATOR.supports("THB"));
        assertFalse(ProviderRoute.Provider.BANK_SIMULATOR.supports("BRL"));
        assertTrue(ProviderRoute.Provider.WALLET_SIMULATOR.supports("AUD"));
        assertTrue(ProviderRoute.Provider.WALLET_SIMULATOR.supports("CAD"));
        assertFalse(ProviderRoute.Provider.WALLET_SIMULATOR.supports("BRL"));
    }

    @Test
    void routingRuleAndResolutionPreserveFailoverMetadata() {
        Instant now = Instant.now();
        ProviderRoute.RoutingRule rule = new ProviderRoute.RoutingRule(
                UUID.randomUUID(), "m-1", "USD", 1,
                1_000L, 50_000L,
                ProviderRoute.Provider.WALLET_SIMULATOR,
                ProviderRoute.Provider.CARD_SIMULATOR,
                true, now, now);
        assertEquals(ProviderRoute.Provider.WALLET_SIMULATOR, rule.primaryProvider());
        assertEquals(ProviderRoute.Provider.CARD_SIMULATOR, rule.fallbackProvider());
        assertTrue(rule.enabled());

        ProviderRoute.Resolution res = new ProviderRoute.Resolution(
                rule.primaryProvider(), rule.fallbackProvider(), 3);
        assertEquals(3, res.routeRevision());
        assertNotEquals(res.primaryProvider(), res.fallbackProvider());
    }
}
