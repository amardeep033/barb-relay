package com.barbrelay.core.common.security;

import com.barbrelay.core.apikey.ApiKeyService;
import com.barbrelay.core.apikey.ApiKeyPrincipal;
import com.barbrelay.core.auth.JwtUser;
import com.barbrelay.core.auth.access.ResourceAccess;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/** Application-scoped authorization using live dashboard access or an active API key. */
@Component
public class ApplicationAuthorization {
    private final ApiKeyService keys;
    private final ResourceAccess access;

    public ApplicationAuthorization(ApiKeyService keys, ResourceAccess access) {
        this.keys = keys;
        this.access = access;
    }

    public boolean allowed(UUID app_id) {
        var key = ApiKeyPrincipal.current();
        if (key != null)
            return key.applicationId().equals(app_id);
        if (JwtUser.current() != null) {
            access.application(app_id);
            return true;
        }
        return false;
    }

    public void authorize(UUID app_id, String api_key) {
        if (api_key == null && JwtUser.current() != null) {
            access.application(app_id);
            return;
        }

        // An explicitly supplied API key must not fall back to dashboard credentials.
        var key = ApiKeyPrincipal.current();
        if (key == null)
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid API key");
        if (!key.applicationId().equals(app_id)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "API key belongs to another application");
        }
        // Recheck revocation after the caller acquires the application mutation lock.
        keys.requireActive(key);
    }
}
