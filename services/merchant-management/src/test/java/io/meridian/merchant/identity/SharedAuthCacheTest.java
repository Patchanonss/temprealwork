package io.meridian.merchant.identity;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SharedAuthCacheTest {
    @Test
    void bumpsMerchantVersionKeyWhenEnabled() {
        Map<String, Long> counters = new HashMap<>();
        SharedAuthCache cache = new SharedAuthCache(true, key -> counters.merge(key, 1L, Long::sum));

        cache.bumpVersion("m-123");
        cache.bumpVersion("m-123");

        assertEquals(2L, counters.get("merchant:m-123:auth_ver"));
    }

    @Test
    void skipsWhenDisabledAndSwallowsRedisFailures() {
        SharedAuthCache disabled = new SharedAuthCache(false, key -> {
            throw new AssertionError("Should not invoke Redis when disabled");
        });
        assertDoesNotThrow(() -> disabled.bumpVersion("m-123"));

        SharedAuthCache failing = new SharedAuthCache(true, key -> {
            throw new RuntimeException("connection refused");
        });
        assertDoesNotThrow(() -> failing.bumpVersion("m-123"));
    }
}
