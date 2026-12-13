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

class EndpointGatesTest {
    @Test void acquiredPermitIsReleasedOnlyOnce() {
        var redis = mock(StringRedisTemplate.class);
        when(redis.execute(ArgumentMatchers.<RedisScript<Long>>notNull(), anyList(), any(), any(), any())).thenReturn(1L);
        UUID endpoint = UUID.randomUUID();
        var permit = new EndpointGates(redis, 120000).tryAcquire(endpoint, 2);
        assertNotNull(permit);
        permit.close();
        permit.close();
        verify(redis, times(1)).execute(ArgumentMatchers.<RedisScript<Long>>notNull(), eq(List.of("barb-relay:concurrency:endpoint:" + endpoint)), anyString());
    }

    @Test void deniedPermitDoesNotBlock() {
        var redis = mock(StringRedisTemplate.class);
        when(redis.execute(ArgumentMatchers.<RedisScript<Long>>notNull(), anyList(), any(), any(), any())).thenReturn(0L);
        assertNull(new EndpointGates(redis, 120000).tryAcquire(UUID.randomUUID(), 1));
    }

    @Test void redisFailureDoesNotAllowDelivery() {
        var redis = mock(StringRedisTemplate.class);
        when(redis.execute(ArgumentMatchers.<RedisScript<Long>>notNull(), anyList(), any(), any(), any())).thenThrow(new IllegalStateException("Redis unavailable"));
        assertThrows(IllegalStateException.class, () -> new EndpointGates(redis, 120000).tryAcquire(UUID.randomUUID(), 1));
    }

    @Test void uncertainRequestRetainsPermitUntilLeaseExpiry() {
        var redis = mock(StringRedisTemplate.class);
        when(redis.execute(ArgumentMatchers.<RedisScript<Long>>notNull(), anyList(), any(), any(), any())).thenReturn(1L);
        var permit = new EndpointGates(redis, 120000).tryAcquire(UUID.randomUUID(), 1);
        permit.retainUntilExpiry();
        permit.close();
        verify(redis, never()).execute(ArgumentMatchers.<RedisScript<Long>>notNull(), anyList(), anyString());
    }

    @Test void leaseMustExceedWebhookTimeout() {
        var redis = mock(StringRedisTemplate.class);
        assertThrows(IllegalArgumentException.class, () -> new EndpointGates(redis, 60000));
    }
}
