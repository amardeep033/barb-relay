package com.barbrelay.delivery.endpoint;

import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

@Component
public class EndpointRateLimiter {
    private static final String KEY_PREFIX = "barb-relay:rate:endpoint:";
    private static final DefaultRedisScript<Long> TOKEN_BUCKET = new DefaultRedisScript<>();
    static {
        TOKEN_BUCKET.setLocation(new ClassPathResource("redis/token_bucket.lua"));
        TOKEN_BUCKET.setResultType(Long.class);
    }

    private final StringRedisTemplate redis;
    private final int burstSeconds;
    private final long keyTtlMs;

    public EndpointRateLimiter(StringRedisTemplate redis,
            @Value("${app.webhook.rate-limit.burst-seconds:1}") int burstSeconds,
            @Value("${app.webhook.rate-limit.key-ttl-ms:120000}") long keyTtlMs) {
        if (burstSeconds < 1 || burstSeconds > 60 || keyTtlMs < 1)
            throw new IllegalArgumentException("Invalid webhook rate limiter configuration");
        this.redis = redis;
        this.burstSeconds = burstSeconds;
        this.keyTtlMs = keyTtlMs;
    }

    // Shared per endpoint across BarbRelay Delivery instances; Redis failure propagates so delivery is deferred.
    public boolean tryAcquire(UUID endpointId, int ratePerSecond) {
        if (endpointId == null || ratePerSecond < 1 || ratePerSecond > 100000)
            throw new IllegalArgumentException("Invalid endpoint rate limit");
        Long result = redis.execute(TOKEN_BUCKET, List.of(KEY_PREFIX + endpointId),
                Integer.toString(ratePerSecond), Integer.toString(burstSeconds), Long.toString(keyTtlMs));
        if (result == null || (result != 0 && result != 1))
            throw new IllegalStateException("Invalid response from endpoint rate limiter");
        return result == 1;
    }
}
