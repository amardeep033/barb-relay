package com.barbrelay.core.common.security;

import com.barbrelay.core.apikey.ApiKeyService;
import com.barbrelay.core.apikey.ApiKeyPrincipal;
import com.barbrelay.core.auth.JwtUser;
import com.barbrelay.core.auth.access.ResourceAccess;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ApplicationAuthorizationTest {
    @Mock ApiKeyService keys;
    @Mock ResourceAccess access;
    private ApplicationAuthorization authorization;
    private final UUID appId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        SecurityContextHolder.clearContext();
        authorization = new ApplicationAuthorization(keys, access);
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void dashboardWithoutApiKeyChecksLiveApplicationAccess() {
        dashboardUser();
        authorization.authorize(appId, null);
        verify(access).application(appId);
        verifyNoInteractions(keys);
    }

    @Test
    void validApiKeyForApplicationIsAccepted() {
        var principal = apiKey(appId);
        authorization.authorize(appId, "key");
        verify(keys).requireActive(principal);
        verifyNoInteractions(access);
    }

    @Test
    void anotherApplicationsKeyIsForbiddenEvenWithDashboardPrincipal() {
        apiKey(UUID.randomUUID());
        var failure = assertThrows(ResponseStatusException.class, () -> authorization.authorize(appId, "key"));
        assertEquals(403, failure.getStatusCode().value());
        verifyNoInteractions(access);
    }

    @ParameterizedTest
    @ValueSource(strings = {"invalid", "", " "})
    void invalidExplicitKeyNeverFallsBackToDashboard(String key) {
        dashboardUser();
        assertEquals(401, assertThrows(ResponseStatusException.class, () -> authorization.authorize(appId, key)).getStatusCode().value());
        verifyNoInteractions(access);
    }

    @Test
    void missingCredentialsAreRejected() {
        var failure = assertThrows(ResponseStatusException.class, () -> authorization.authorize(appId, null));
        assertEquals(401, failure.getStatusCode().value());
        verifyNoInteractions(access);
    }

    private ApiKeyPrincipal apiKey(UUID applicationId) {
        var key = new ApiKeyPrincipal(UUID.randomUUID(), applicationId);
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(key, null, List.of()));
        return key;
    }

    private void dashboardUser() {
        var user = new JwtUser(UUID.randomUUID(), "USER", UUID.randomUUID(), Instant.now().plusSeconds(60));
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(user, null, List.of()));
    }
}
