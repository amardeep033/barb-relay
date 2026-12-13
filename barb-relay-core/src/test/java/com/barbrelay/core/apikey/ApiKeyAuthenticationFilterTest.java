package com.barbrelay.core.apikey;

import com.barbrelay.contracts.http.HttpHeaderNames;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ApiKeyAuthenticationFilterTest {
    private final ApiKeyService keys = mock(ApiKeyService.class);
    private final ApiKeyAuthenticationFilter filter = new ApiKeyAuthenticationFilter(keys);
    private final UUID app = UUID.randomUUID();

    @AfterEach void clear() { SecurityContextHolder.clearContext(); }

    @Test void authenticatesAllSupportedRoutes() throws Exception {
        String root = "/api/v1/applications/" + app;
        String id = UUID.randomUUID().toString();
        var principal = new ApiKeyPrincipal(UUID.randomUUID(), app);
        when(keys.authenticatePrincipal("key")).thenReturn(principal);
        for (String route : List.of("POST " + root + "/events", "GET " + root + "/events",
                "GET " + root + "/events/" + id, "GET " + root + "/deliveries",
                "GET " + root + "/deliveries/" + id, "GET " + root + "/activity-summary",
                "POST " + root + "/deliveries/" + id + "/replay")) {
            String[] parts = route.split(" ");
            var request = new MockHttpServletRequest(parts[0], parts[1]);
            request.addHeader(HttpHeaderNames.API_KEY, "key");
            var response = new MockHttpServletResponse();
            var chain = new MockFilterChain();
            filter.doFilter(request, response, chain);
            assertSame(principal, ApiKeyPrincipal.current());
            assertNotNull(chain.getRequest());
            SecurityContextHolder.clearContext();
        }
        verify(keys, times(7)).authenticatePrincipal("key");
    }

    @Test void rejectsInvalidKeyEvenWhenAnotherAuthenticationExists() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated("dashboard", null, List.of()));
        var request = new MockHttpServletRequest("GET", "/api/v1/applications/" + app + "/events");
        request.addHeader(HttpHeaderNames.API_KEY, "bad");
        when(keys.authenticatePrincipal("bad")).thenThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        var response = new MockHttpServletResponse();
        var chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        assertEquals(401, response.getStatus());
        assertNull(chain.getRequest());
        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test void ignoresKeyOnUnsupportedRoute() throws Exception {
        var request = new MockHttpServletRequest("POST", "/api/v1/applications/" + app + "/endpoints");
        request.addHeader(HttpHeaderNames.API_KEY, "key");
        var chain = new MockFilterChain();
        filter.doFilter(request, new MockHttpServletResponse(), chain);
        verifyNoInteractions(keys);
        assertNotNull(chain.getRequest());
    }
}
