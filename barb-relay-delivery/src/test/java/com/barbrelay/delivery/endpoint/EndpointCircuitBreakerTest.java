package com.barbrelay.delivery.endpoint;

import org.mockito.ArgumentMatchers;

import com.barbrelay.delivery.delivery.dto.WebhookResult;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class EndpointCircuitBreakerTest {
    @Test void redistributionDefersWhenCircuitIsOpen() {
        var redis = mock(StringRedisTemplate.class);
        when(redis.execute(ArgumentMatchers.<RedisScript<String>>notNull(), anyList(), any(), any(), any())).thenReturn("");
        assertNull(new EndpointCircuitBreaker(redis, 5, 30000, 120000, 3600000).tryAcquire(UUID.randomUUID()));
    }

    @Test void invalidConfigurationAndRedisFailureAreRejected() {
        var redis = mock(StringRedisTemplate.class);
        assertThrows(IllegalArgumentException.class, () -> new EndpointCircuitBreaker(redis, 0, 30000, 120000, 3600000));
        assertThrows(IllegalArgumentException.class, () -> new EndpointCircuitBreaker(redis, 5, 30000, 120000, 100000));
        when(redis.execute(ArgumentMatchers.<RedisScript<String>>notNull(), anyList(), any(), any(), any())).thenThrow(new IllegalStateException("Redis unavailable"));
        assertThrows(IllegalStateException.class, () -> new EndpointCircuitBreaker(redis, 5, 30000, 120000, 3600000).tryAcquire(UUID.randomUUID()));
    }

    @Test void redisFailureAfterWebhookDoesNotThrowOrResend() {
        var redis = mock(StringRedisTemplate.class);
        when(redis.execute(ArgumentMatchers.<RedisScript<String>>notNull(), anyList(), any(), any(), any())).thenReturn("C:abc");
        when(redis.execute(ArgumentMatchers.<RedisScript<String>>notNull(), anyList(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new IllegalStateException("Redis unavailable"));
        var permit = new EndpointCircuitBreaker(redis, 5, 30000, 120000, 3600000).tryAcquire(UUID.randomUUID());
        var now = Instant.now();
        assertDoesNotThrow(() -> permit.record(new WebhookResult(200, null, false, now, now)));
    }
}
