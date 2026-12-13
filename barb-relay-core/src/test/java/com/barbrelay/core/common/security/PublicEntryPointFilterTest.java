package com.barbrelay.core.common.security;

import com.barbrelay.core.user.RegistrationRateLimiter;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PublicEntryPointFilterTest {
    private final RegistrationRateLimiter limiter = mock(RegistrationRateLimiter.class);
    private final FilterChain chain = mock(FilterChain.class);

    private MockHttpServletResponse call(String method, String path, boolean registration, boolean ingestion) throws Exception {
        var request = new MockHttpServletRequest(method, path);
        request.setRemoteAddr("192.0.2.1");
        request.addHeader("X-Forwarded-For", "198.51.100.1");
        request.addHeader("CF-Connecting-IP", "203.0.113.1");
        var response = new MockHttpServletResponse();
        new PublicEntryPointFilter(limiter, registration, ingestion).doFilter(request, response, chain);
        return response;
    }

    @Test void disabledRegistrationRejectsBeforeRedisAndBusinessProcessing() throws Exception {
        var response = call("POST", "/api/v1/users", false, true);
        assertEquals(503, response.getStatus());
        assertEquals("60", response.getHeader("Retry-After"));
        verifyNoInteractions(limiter, chain);
    }

    @Test void disabledIngestionDoesNotBlockReadsCancellationOrLogin() throws Exception {
        assertEquals(503, call("POST", "/api/v1/applications/test/events", true, false).getStatus());
        verifyNoInteractions(limiter, chain);
        for (String path : new String[]{"/api/v1/auth/login", "/api/v1/applications/test/deliveries/cancel"})
            assertEquals(200, call("POST", path, false, false).getStatus());
        assertEquals(200, call("GET", "/api/v1/applications/test/events", false, false).getStatus());
        verify(chain, times(3)).doFilter(any(), any());
    }

    @Test void usesOnlyTheResolvedPeerAddressAndPreservesRetryAfter() throws Exception {
        when(limiter.retryAfter("192.0.2.1")).thenReturn(123L);
        var response = call("POST", "/api/v1/users", true, true);
        assertEquals(429, response.getStatus());
        assertEquals("123", response.getHeader("Retry-After"));
        assertEquals("no-store", response.getHeader("Cache-Control"));
        verify(limiter).retryAfter("192.0.2.1");
        verifyNoInteractions(chain);
    }

    @Test void redisFailureDoesNotAllowRegistration() throws Exception {
        when(limiter.retryAfter(any())).thenThrow(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE));
        assertEquals(503, call("POST", "/api/v1/users", true, true).getStatus());
        verifyNoInteractions(chain);
    }

    @Test void enabledEntryPointsContinueNormally() throws Exception {
        call("POST", "/api/v1/users", true, true);
        call("POST", "/api/v1/applications/test/events", true, true);
        verify(chain, times(2)).doFilter(any(), any());
    }
}
