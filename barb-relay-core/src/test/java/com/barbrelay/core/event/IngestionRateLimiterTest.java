package com.barbrelay.core.event;

import org.mockito.ArgumentMatchers;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class IngestionRateLimiterTest {
    @Test void checksApplicationBucketAndRejectsExcess() {
        var redis = mock(StringRedisTemplate.class);
        var limiter = new IngestionRateLimiter(redis, 10, 2, 5000);
        var app = UUID.randomUUID();
        when(redis.execute(ArgumentMatchers.<RedisScript<Long>>notNull(), anyList(), any(), any(), any())).thenReturn(1L, 0L);
        limiter.enforce(app);
        assertEquals(429, assertThrows(ResponseStatusException.class, () -> limiter.enforce(app)).getStatusCode().value());
        verify(redis, times(2)).execute(ArgumentMatchers.<RedisScript<Long>>notNull(), eq(List.of("barb-relay:rate:ingestion:application:" + app)), eq("10"), eq("2"), eq("5000"));
    }

    @Test void redisFailureOrUnexpectedResponseFailsClosed() {
        var redis = mock(StringRedisTemplate.class);
        var limiter = new IngestionRateLimiter(redis, 1, 1, 1000);
        when(redis.execute(ArgumentMatchers.<RedisScript<Long>>notNull(), anyList(), any(), any(), any()))
                .thenThrow(new DataAccessResourceFailureException("unavailable")).thenReturn(null, 2L);
        for (int requestIndex = 0; requestIndex < 3; requestIndex++)
            assertEquals(503, assertThrows(ResponseStatusException.class, () -> limiter.enforce(UUID.randomUUID())).getStatusCode().value());
    }

    @Test void rejectsInvalidConfiguration() {
        assertThrows(IllegalArgumentException.class, () -> new IngestionRateLimiter(mock(StringRedisTemplate.class), 0, 1, 1000));
        assertThrows(IllegalArgumentException.class, () -> new IngestionRateLimiter(mock(StringRedisTemplate.class), 1, 0, 1000));
        assertThrows(IllegalArgumentException.class, () -> new IngestionRateLimiter(mock(StringRedisTemplate.class), 1, 1, 0));
    }
}
