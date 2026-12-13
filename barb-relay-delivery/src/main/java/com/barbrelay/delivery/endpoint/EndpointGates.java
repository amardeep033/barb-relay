package com.barbrelay.delivery.endpoint;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

// Redis-backed per-endpoint concurrency limit shared across BarbRelay Delivery instances.
@Component
public class EndpointGates {
    private static final Logger log = LoggerFactory.getLogger(EndpointGates.class);
    private static final String KEY_PREFIX = "barb-relay:concurrency:endpoint:";
    private static final DefaultRedisScript<Long> ACQUIRE = script("redis/semaphore_acquire.lua");
    private static final DefaultRedisScript<Long> RELEASE = script("redis/semaphore_release.lua");
    private final StringRedisTemplate redis;
    private final long leaseMs;

    public EndpointGates(StringRedisTemplate redis, @Value("${app.webhook.concurrency.lease-ms:120000}") long leaseMs) {
        // Maximum configured webhook timeout is 60 seconds; leave time for setup and cancellation.
        if (leaseMs < 70000 || leaseMs > 3600000)
            throw new IllegalArgumentException("Concurrency permit lease must be between 70000 and 3600000 ms");
        this.redis = redis;
        this.leaseMs = leaseMs;
    }

    public Permit tryAcquire(UUID id, int concurrency) {
        if (id == null || concurrency < 1 || concurrency > 1000)
            throw new IllegalArgumentException("Invalid endpoint concurrency limit");
        String key = KEY_PREFIX + id;
        String owner = UUID.randomUUID().toString();
        Long result = redis.execute(ACQUIRE, List.of(key), owner, Integer.toString(concurrency), Long.toString(leaseMs));
        if (result == null || (result != 0 && result != 1))
            throw new IllegalStateException("Invalid response from endpoint concurrency gate");
        return result == 1 ? new Permit(redis, key, owner) : null;
    }

    public static final class Permit implements AutoCloseable {
        private final StringRedisTemplate redis;
        private final String key;
        private final String owner;
        private final AtomicBoolean closed = new AtomicBoolean();

        private Permit(StringRedisTemplate redis, String key, String owner) {
            this.redis = redis;
            this.key = key;
            this.owner = owner;
        }

        // A cancelled request may still be unwinding; keep its slot until the lease expires.
        public void retainUntilExpiry() {
            closed.set(true);
        }

        @Override
        public void close() {
            if (!closed.compareAndSet(false, true))
                return;
            try {
                redis.execute(RELEASE, List.of(key), owner);
            } catch (RuntimeException ex) {
                // Do not roll back a completed webhook because release failed; the lease will expire.
                log.warn("Unable to release endpoint concurrency permit; lease will expire ({})", ex.getClass().getSimpleName());
            }
        }
    }

    private static DefaultRedisScript<Long> script(String path) {
        var script = new DefaultRedisScript<Long>();
        script.setLocation(new ClassPathResource(path));
        script.setResultType(Long.class);
        return script;
    }
}
