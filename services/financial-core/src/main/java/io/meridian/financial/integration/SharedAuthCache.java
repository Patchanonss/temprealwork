package io.meridian.financial.integration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;

@Component
public class SharedAuthCache {
    public interface Ops {
        String get(String key);
        void set(String key, String value, Duration ttl);
        Long increment(String key);
    }

    private static final Logger log = LoggerFactory.getLogger(SharedAuthCache.class);
    private final boolean enabled;
    private final Ops ops;

    @Autowired
    public SharedAuthCache(ObjectProvider<StringRedisTemplate> redisProvider,
                           @Value("${meridian.redis.enabled:false}") boolean enabled) {
        this.enabled = enabled;
        this.ops = new Ops() {
            private StringRedisTemplate client() {
                StringRedisTemplate redis = redisProvider.getIfAvailable();
                if (redis == null) throw new IllegalStateException("Redis template unavailable");
                return redis;
            }

            @Override
            public String get(String key) {
                return client().opsForValue().get(key);
            }

            @Override
            public void set(String key, String value, Duration ttl) {
                client().opsForValue().set(key, value, ttl);
            }

            @Override
            public Long increment(String key) {
                return client().opsForValue().increment(key);
            }
        };
    }

    SharedAuthCache(boolean enabled, Ops ops) {
        this.enabled = enabled;
        this.ops = ops;
    }

    public static String versionKey(String merchantId) {
        return "merchant:" + merchantId + ":auth_ver";
    }

    public static String entryKey(String merchantId, String version, String tokenHash) {
        return "auth:" + merchantId + ":" + version + ":" + tokenHash;
    }

    public Optional<String> currentVersion(String merchantId) {
        if (!enabled) return Optional.empty();
        try {
            String value = ops.get(versionKey(merchantId));
            return Optional.of(value == null || value.isBlank() ? "0" : value);
        } catch (Exception e) {
            log.warn("auth_cache_version_read_failed merchant_id={} error={}", merchantId, e.getMessage());
            return Optional.empty();
        }
    }

    public Optional<String> get(String merchantId, String version, String tokenHash) {
        if (!enabled || version == null) return Optional.empty();
        try {
            return Optional.ofNullable(ops.get(entryKey(merchantId, version, tokenHash)));
        } catch (Exception e) {
            log.warn("auth_cache_get_failed merchant_id={} error={}", merchantId, e.getMessage());
            return Optional.empty();
        }
    }

    public void put(String merchantId, String version, String tokenHash, String jsonValue, long ttlMs) {
        if (!enabled || version == null || ttlMs <= 0) return;
        try {
            ops.set(entryKey(merchantId, version, tokenHash), jsonValue, Duration.ofMillis(ttlMs));
        } catch (Exception e) {
            log.warn("auth_cache_put_failed merchant_id={} error={}", merchantId, e.getMessage());
        }
    }

    public void invalidate(String merchantId) {
        if (!enabled || merchantId == null || merchantId.isBlank()) return;
        try {
            ops.increment(versionKey(merchantId));
        } catch (Exception e) {
            log.warn("auth_cache_invalidate_failed merchant_id={} error={}", merchantId, e.getMessage());
        }
    }
}
