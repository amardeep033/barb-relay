package com.barbrelay.core.user;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SuppressWarnings({"unchecked", "rawtypes"})
class RegistrationRateLimiterTest {
    @Test void hashesTheAddressAndReturnsTheSharedWindowDecision() {
        var redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), any(), any())).thenReturn(0L, 42L);
        var limiter = new RegistrationRateLimiter(redis, 5, 900);
        assertEquals(0, limiter.retryAfter("192.0.2.1"));
        assertEquals(42, limiter.retryAfter("192.0.2.1"));
        var keys = ArgumentCaptor.forClass(List.class);
        verify(redis, times(2)).execute(any(RedisScript.class), keys.capture(), eq("5"), eq("900"));
        assertEquals(keys.getAllValues().get(0), keys.getAllValues().get(1));
        assertFalse(keys.getValue().toString().contains("192.0.2.1"));
    }

    @Test void unavailableOrInvalidRedisResultsFailClosed() {
        var redis = mock(StringRedisTemplate.class);
        var limiter = new RegistrationRateLimiter(redis, 5, 900);
        when(redis.execute(any(RedisScript.class), anyList(), any(), any()))
                .thenReturn(null, -1L, 901L).thenThrow(new DataAccessResourceFailureException("unavailable"));
        for (int scenario = 0; scenario < 4; scenario++)
            assertEquals(503, assertThrows(ResponseStatusException.class, () -> limiter.retryAfter("192.0.2.1")).getStatusCode().value());
    }

    @Test void rejectsInvalidConfiguration() {
        var redis = mock(StringRedisTemplate.class);
        assertThrows(IllegalArgumentException.class, () -> new RegistrationRateLimiter(redis, 0, 900));
        assertThrows(IllegalArgumentException.class, () -> new RegistrationRateLimiter(redis, 5, 0));
    }
}
