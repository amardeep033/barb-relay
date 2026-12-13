package com.barbrelay.delivery.endpoint;

import org.mockito.ArgumentMatchers;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class EndpointRateLimiterTest {
    @Test void executesSharedEndpointBucketAndReturnsItsDecision() {
        var redis = mock(StringRedisTemplate.class);
        UUID endpoint = UUID.randomUUID();
        when(redis.execute(ArgumentMatchers.<RedisScript<Long>>notNull(), anyList(), any(), any(), any())).thenReturn(1L, 0L);
        var limiter = new EndpointRateLimiter(redis, 1, 120000);
        assertTrue(limiter.tryAcquire(endpoint, 10));
        assertFalse(limiter.tryAcquire(endpoint, 10));
        verify(redis, times(2)).execute(ArgumentMatchers.<RedisScript<Long>>notNull(), eq(List.of("barb-relay:rate:endpoint:" + endpoint)), eq("10"), eq("1"), eq("120000"));
    }

    @Test void redisFailureDoesNotAllowDelivery() {
        var redis = mock(StringRedisTemplate.class);
        when(redis.execute(ArgumentMatchers.<RedisScript<Long>>notNull(), anyList(), any(), any(), any())).thenThrow(new IllegalStateException("Redis unavailable"));
        assertThrows(IllegalStateException.class, () -> new EndpointRateLimiter(redis, 1, 1000).tryAcquire(UUID.randomUUID(), 1));
    }

    @Test void invalidConfigurationIsRejected() {
        var redis = mock(StringRedisTemplate.class);
        assertThrows(IllegalArgumentException.class, () -> new EndpointRateLimiter(redis, 0, 1000));
        assertThrows(IllegalArgumentException.class, () -> new EndpointRateLimiter(redis, 1, 0));
    }
}
