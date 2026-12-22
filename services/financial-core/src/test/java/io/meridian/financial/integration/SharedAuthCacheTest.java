package io.meridian.financial.integration;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class SharedAuthCacheTest {
    private static class InMemoryOps implements SharedAuthCache.Ops {
        final Map<String, String> values = new HashMap<>();
        Duration lastTtl;

        @Override
        public String get(String key) {
            return values.get(key);
        }

        @Override
        public void set(String key, String value, Duration ttl) {
            values.put(key, value);
            lastTtl = ttl;
        }

        @Override
        public Long increment(String key) {
            long next = Long.parseLong(values.getOrDefault(key, "0")) + 1L;
            values.put(key, Long.toString(next));
            return next;
        }
    }

    @Test
    void cachesUnderMerchantVersionAndInvalidatesInO1() {
        InMemoryOps ops = new InMemoryOps();
        SharedAuthCache cache = new SharedAuthCache(true, ops);

        String v0 = cache.currentVersion("m-1").orElseThrow();
        assertEquals("0", v0);
        assertTrue(cache.get("m-1", v0, "hashA").isEmpty());

        cache.put("m-1", v0, "hashA", "{\"role\":\"READ_ONLY\"}", 5000);
        assertEquals(Duration.ofMillis(5000), ops.lastTtl);
        assertEquals(Optional.of("{\"role\":\"READ_ONLY\"}"), cache.get("m-1", v0, "hashA"));

        // Immediate version bump invalidates cached credentials without KEYS/SCAN.
        cache.invalidate("m-1");
        String v1 = cache.currentVersion("m-1").orElseThrow();
        assertEquals("1", v1);
        assertTrue(cache.get("m-1", v1, "hashA").isEmpty());

        // A stale mid-flight write using pre-bump version v0 is never read under v1.
        cache.put("m-1", v0, "hashA", "{\"role\":\"STALE\"}", 5000);
        assertTrue(cache.get("m-1", v1, "hashA").isEmpty());
    }

    @Test
    void fallsBackGracefullyWhenDisabledOrUnavailable() {
        SharedAuthCache disabled = new SharedAuthCache(false, new SharedAuthCache.Ops() {
            @Override public String get(String key) { throw new AssertionError("must not call get"); }
            @Override public void set(String key, String value, Duration ttl) { throw new AssertionError("must not call set"); }
            @Override public Long increment(String key) { throw new AssertionError("must not call incr"); }
        });
        assertTrue(disabled.currentVersion("m-1").isEmpty());
        assertDoesNotThrow(() -> disabled.put("m-1", "0", "h", "{}", 1000));
        assertDoesNotThrow(() -> disabled.invalidate("m-1"));

        SharedAuthCache down = new SharedAuthCache(true, new SharedAuthCache.Ops() {
            @Override public String get(String key) { throw new RuntimeException("redis down"); }
            @Override public void set(String key, String value, Duration ttl) { throw new RuntimeException("redis down"); }
            @Override public Long increment(String key) { throw new RuntimeException("redis down"); }
        });
        assertTrue(down.currentVersion("m-1").isEmpty());
        assertTrue(down.get("m-1", "0", "h").isEmpty());
        assertDoesNotThrow(() -> down.put("m-1", "0", "h", "{}", 1000));
        assertDoesNotThrow(() -> down.invalidate("m-1"));
    }
}
