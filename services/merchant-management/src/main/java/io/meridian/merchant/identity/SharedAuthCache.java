package io.meridian.merchant.identity;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Component
public class SharedAuthCache {
    public interface CounterOps {
        Long increment(String key);
    }

    private static final Logger log = LoggerFactory.getLogger(SharedAuthCache.class);
    private final boolean enabled;
    private final CounterOps counter;

    @Autowired
    public SharedAuthCache(ObjectProvider<StringRedisTemplate> redisProvider,
                           @Value("${meridian.redis.enabled:false}") boolean enabled) {
        this.enabled = enabled;
        this.counter = key -> {
            StringRedisTemplate redis = redisProvider.getIfAvailable();
            return redis == null ? null : redis.opsForValue().increment(key);
        };
    }

    SharedAuthCache(boolean enabled, CounterOps counter) {
        this.enabled = enabled;
        this.counter = counter;
    }

    public static String versionKey(String merchantId) {
        return "merchant:" + merchantId + ":auth_ver";
    }

    public void bumpVersion(String merchantId) {
        if (!enabled || merchantId == null || merchantId.isBlank()) return;
        try {
            Long next = counter.increment(versionKey(merchantId));
            log.debug("auth_cache_version_bumped merchant_id={} version={}", merchantId, next);
        } catch (Exception e) {
            log.warn("auth_cache_bump_failed merchant_id={} error={}", merchantId, e.getMessage());
        }
    }
}
