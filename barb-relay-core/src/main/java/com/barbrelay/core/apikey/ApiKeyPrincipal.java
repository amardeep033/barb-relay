package com.barbrelay.core.apikey;

import java.util.UUID;
import org.springframework.security.core.context.SecurityContextHolder;

public record ApiKeyPrincipal(UUID id, UUID applicationId) {
    public static ApiKeyPrincipal current() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getPrincipal() instanceof ApiKeyPrincipal key ? key : null;
    }
}
