package com.barbrelay.core.auth;

import com.barbrelay.core.common.DomainValues;
import java.time.Instant;
import java.util.UUID;
import org.springframework.security.core.context.SecurityContextHolder;

public record JwtUser(UUID id, String role, UUID tokenId, Instant expiresAt) {
    public boolean admin() {
        return DomainValues.ADMIN.equals(role);
    }

    public static JwtUser current() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getPrincipal() instanceof JwtUser user ? user : null;
    }
}
