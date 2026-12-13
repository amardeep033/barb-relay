package com.barbrelay.delivery.endpoint;

import java.util.ArrayList;
import java.util.concurrent.Callable;
import com.barbrelay.delivery.delivery.dto.WebhookResult;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import static org.junit.jupiter.api.Assertions.*;

@Tag("integration")
@EnabledIfEnvironmentVariable(named = "RELAY_REDIS_TEST", matches = "true")
class EndpointCircuitBreakerRedisTest {
    @Test void permanentHttpResponsesResetFailuresButLocalPolicyFailuresAreNeutral() {
        int port = Integer.parseInt(System.getenv().getOrDefault("RELAY_REDIS_TEST_PORT", "16379"));
        var factory = new LettuceConnectionFactory(new RedisStandaloneConfiguration("127.0.0.1", port));
        factory.afterPropertiesSet(); factory.start();
        var redis = new StringRedisTemplate(factory);
        UUID endpoint = UUID.randomUUID();
        String key = "barb-relay:circuit:endpoint:" + endpoint;
        var now = Instant.now();
        try {
            var breaker = new EndpointCircuitBreaker(redis, 2, 30000, 120000, 3600000);
            breaker.tryAcquire(endpoint).record(new WebhookResult(503, "HTTP 503", true, now, now));
            try (var permit = breaker.tryAcquire(endpoint)) {
                permit.record(new WebhookResult(null, "Webhook destination is not allowed", false, now, now));
            }
            assertEquals("1", redis.opsForHash().get(key, "failures"));
            breaker.tryAcquire(endpoint).record(new WebhookResult(400, "HTTP 400", false, now, now));
            assertEquals("0", redis.opsForHash().get(key, "failures"));
            breaker.tryAcquire(endpoint).record(new WebhookResult(429, "HTTP 429", true, now, now));
            breaker.tryAcquire(endpoint).record(new WebhookResult(null, "Request timed out", true, now, now));
            assertNull(breaker.tryAcquire(endpoint));
        } finally { redis.delete(key); factory.destroy(); }
    }

    @Test void sharedBreakerOpensAllowsOneProbeAndIgnoresStaleOutcomes() throws Exception {
        int port = Integer.parseInt(System.getenv().getOrDefault("RELAY_REDIS_TEST_PORT", "16379"));
        var factory = new LettuceConnectionFactory(new RedisStandaloneConfiguration("127.0.0.1", port));
        factory.afterPropertiesSet(); factory.start();
        var redis = new StringRedisTemplate(factory);
        UUID endpoint = UUID.randomUUID();
        String key = "barb-relay:circuit:endpoint:" + endpoint;
        var now = Instant.now();
        var failure = new WebhookResult(503, "HTTP 503", true, now, now);
        var success = new WebhookResult(200, null, false, now, now);
        try {
            var first = new EndpointCircuitBreaker(redis, 2, 30000, 120000, 3600000);
            var second = new EndpointCircuitBreaker(redis, 2, 30000, 120000, 3600000);
            var stale = first.tryAcquire(endpoint);
            first.tryAcquire(endpoint).record(failure);
            assertNotNull(second.tryAcquire(endpoint));
            second.tryAcquire(endpoint).record(failure);
            assertNull(first.tryAcquire(endpoint));
            stale.record(success); // A result from an earlier CLOSED generation must not close a newer OPEN circuit.
            assertEquals("OPEN", redis.opsForHash().get(key, "state"));
            redis.opsForHash().put(key, "open_until", "0");
            try (var pool = Executors.newFixedThreadPool(12)) {
                var jobs = IntStream.range(0, 24).<Callable<EndpointCircuitBreaker.Permit>>mapToObj(taskIndex ->
                        () -> (taskIndex % 2 == 0 ? first : second).tryAcquire(endpoint)).toList();
                var permits = new ArrayList<EndpointCircuitBreaker.Permit>();
                for (var result : pool.invokeAll(jobs)) if (result.get() != null) permits.add(result.get());
                assertEquals(1, permits.size());
                permits.getFirst().record(failure);
            }
            assertEquals("OPEN", redis.opsForHash().get(key, "state"));
            redis.opsForHash().put(key, "open_until", "0");
            var probe = first.tryAcquire(endpoint);
            assertNotNull(probe);
            assertNull(second.tryAcquire(endpoint));
            probe.record(success);
            assertEquals("CLOSED", redis.opsForHash().get(key, "state"));
            assertNotNull(second.tryAcquire(endpoint));
            assertTrue(redis.getExpire(key) > 0);
        } finally {
            redis.delete(key);
            factory.destroy();
        }
    }

    @Test void abandonedOrExpiredProbeCanBeRetriedAndStaleProbeCannotCloseCircuit() {
        int port = Integer.parseInt(System.getenv().getOrDefault("RELAY_REDIS_TEST_PORT", "16379"));
        var factory = new LettuceConnectionFactory(new RedisStandaloneConfiguration("127.0.0.1", port));
        factory.afterPropertiesSet(); factory.start();
        var redis = new StringRedisTemplate(factory);
        UUID endpoint = UUID.randomUUID();
        String key = "barb-relay:circuit:endpoint:" + endpoint;
        var now = Instant.now();
        try {
            var breaker = new EndpointCircuitBreaker(redis, 1, 30000, 120000, 3600000);
            breaker.tryAcquire(endpoint).record(new WebhookResult(503, "HTTP 503", true, now, now));
            redis.opsForHash().put(key, "open_until", "0");
            breaker.tryAcquire(endpoint).close(); // A local rejection must release the probe without recording an endpoint failure.
            var expired = breaker.tryAcquire(endpoint);
            assertNotNull(expired);
            redis.opsForHash().put(key, "probe_until", "0");
            var replacement = breaker.tryAcquire(endpoint);
            assertNotNull(replacement);
            expired.record(new WebhookResult(200, null, false, now, now));
            assertEquals("HALF_OPEN", redis.opsForHash().get(key, "state"));
            replacement.record(new WebhookResult(200, null, false, now, now));
            assertEquals("CLOSED", redis.opsForHash().get(key, "state"));
        } finally { redis.delete(key); factory.destroy(); }
    }
}
