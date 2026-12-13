package com.barbrelay.core.event;

import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class IngestionRateLimiter {
    private static final String KEY_PREFIX = "barb-relay:rate:ingestion:application:";
    private static final DefaultRedisScript<Long> TOKEN_BUCKET = new DefaultRedisScript<>();
    static {
        TOKEN_BUCKET.setLocation(new ClassPathResource("redis/token_bucket.lua"));
        TOKEN_BUCKET.setResultType(Long.class);
    }

    private final StringRedisTemplate redis;
    private final int ratePerSecond;
    private final int burstSeconds;
    private final long keyTtlMs;

    public IngestionRateLimiter(StringRedisTemplate redis,
            @Value("${app.ingestion.rate-limit.requests-per-second:100}") int ratePerSecond,
            @Value("${app.ingestion.rate-limit.burst-seconds:1}") int burstSeconds,
            @Value("${app.ingestion.rate-limit.key-ttl-ms:120000}") long keyTtlMs) {
        if (ratePerSecond < 1 || ratePerSecond > 100000 || burstSeconds < 1 || burstSeconds > 60 || keyTtlMs < 1)
            throw new IllegalArgumentException("Invalid ingestion rate limiter configuration");
        this.redis = redis;
        this.ratePerSecond = ratePerSecond;
        this.burstSeconds = burstSeconds;
        this.keyTtlMs = keyTtlMs;
    }

    // Every authorized request for the same application shares one bucket across BarbRelay Core instances.
    public void enforce(UUID applicationId) {
        Long result;
        try {
            result = redis.execute(TOKEN_BUCKET, List.of(KEY_PREFIX + applicationId),
                    Integer.toString(ratePerSecond), Integer.toString(burstSeconds), Long.toString(keyTtlMs));
        } catch (DataAccessException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Event ingestion rate limiter unavailable", ex);
        }
        if (result == null || (result != 0 && result != 1))
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Event ingestion rate limiter unavailable");
        if (result == 0)
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Event ingestion rate limit exceeded");
    }
}
