package com.barbrelay.delivery.endpoint;

import com.barbrelay.delivery.delivery.dto.WebhookResult;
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

@Component
public class EndpointCircuitBreaker {
    private static final Logger log = LoggerFactory.getLogger(EndpointCircuitBreaker.class);
    private static final String KEY_PREFIX = "barb-relay:circuit:endpoint:";
    private static final DefaultRedisScript<String> ACQUIRE = script("redis/circuit_breaker_acquire.lua", String.class);
    private static final DefaultRedisScript<Long> RESULT = script("redis/circuit_breaker_result.lua", Long.class);
    private static final DefaultRedisScript<Long> ABANDON = script("redis/circuit_breaker_abandon.lua", Long.class);
    private final StringRedisTemplate redis;
    private final int failureThreshold;
    private final long openMs, probeLeaseMs, stateTtlMs;

    public EndpointCircuitBreaker(StringRedisTemplate redis,
            @Value("${app.webhook.circuit.failure-threshold:5}") int failureThreshold,
            @Value("${app.webhook.circuit.open-ms:30000}") long openMs,
            @Value("${app.webhook.circuit.probe-lease-ms:120000}") long probeLeaseMs,
            @Value("${app.webhook.circuit.state-ttl-ms:3600000}") long stateTtlMs) {
        if (failureThreshold < 1 || openMs < 1 || openMs > 3600000 || probeLeaseMs < 70000
                || probeLeaseMs > 3600000 || stateTtlMs < openMs + probeLeaseMs)
            throw new IllegalArgumentException("Invalid endpoint circuit breaker configuration");
        this.redis = redis;
        this.failureThreshold = failureThreshold;
        this.openMs = openMs;
        this.probeLeaseMs = probeLeaseMs;
        this.stateTtlMs = stateTtlMs;
    }

    // Return null while OPEN or while another instance owns the half-open probe.
    public Permit tryAcquire(UUID endpointId) {
        if (endpointId == null) throw new IllegalArgumentException("Endpoint ID is required");
        String key = KEY_PREFIX + endpointId;
        String token = redis.execute(ACQUIRE, List.of(key), UUID.randomUUID().toString(),
                Long.toString(probeLeaseMs), Long.toString(stateTtlMs));
        if (token == null) throw new IllegalStateException("Invalid circuit breaker response");
        if (token.isEmpty()) return null;
        if (!token.startsWith("C:") && !token.startsWith("H:"))
            throw new IllegalStateException("Invalid circuit breaker permit");
        return new Permit(key, token);
    }

    public final class Permit implements AutoCloseable {
        private final String key, token;
        private final AtomicBoolean finished = new AtomicBoolean();

        private Permit(String key, String token) { this.key = key; this.token = token; }

        // An interrupted request may still be in flight; leave a half-open probe leased.
        public void retainUntilExpiry() { finished.set(true); }

        // A completed HTTP response shows the endpoint is reachable, except retryable overload/server responses.
        // Local SSRF policy or signing failures are neutral and must not trip the endpoint breaker.
        public void record(WebhookResult result) {
            String outcome = outcome(result);
            if (outcome == null) return;
            if (!finished.compareAndSet(false, true)) return;
            try {
                redis.execute(RESULT, List.of(key), token, outcome, Integer.toString(failureThreshold),
                        Long.toString(openMs), Long.toString(stateTtlMs), UUID.randomUUID().toString());
            } catch (RuntimeException ex) {
                // Do not roll back or resend an already completed webhook if Redis becomes unavailable.
                log.warn("Unable to record endpoint circuit result ({})", ex.getClass().getSimpleName());
            }
        }

        @Override public void close() {
            if (!finished.compareAndSet(false, true) || !token.startsWith("H:")) return;
            try {
                redis.execute(ABANDON, List.of(key), token, Long.toString(stateTtlMs));
            } catch (RuntimeException ex) {
                // Another probe can proceed after this probe's lease expires.
                log.warn("Unable to release endpoint circuit probe ({})", ex.getClass().getSimpleName());
            }
        }
    }

    private static String outcome(WebhookResult result) {
        Integer status = result.httpStatus();
        if (status != null && (status >= 500 || status == 408 || status == 425 || status == 429)) return "failure";
        String error = result.error();
        if ("Request timed out".equals(error) || "Response read timed out".equals(error)
                || "Response read failed".equals(error) || "Webhook request failed".equals(error)
                || "Destination resolution failed".equals(error)) return "failure";
        return status != null ? "success" : null;
    }

    private static <T> DefaultRedisScript<T> script(String path, Class<T> resultType) {
        var script = new DefaultRedisScript<T>();
        script.setLocation(new ClassPathResource(path));
        script.setResultType(resultType);
        return script;
    }
}
