package com.barbrelay.core.auth;

import com.barbrelay.core.common.ApiPaths;
import jakarta.servlet.http.*;
import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.stereotype.Component;

@Component
public class JwtCookies {
    public static final String NAME = "ER_ACCESS";
    public static final String REFRESH_NAME = "ER_REFRESH";
    private final JwtTokens tokens;
    private final CookieCsrfTokenRepository csrf;
    private final boolean secure;

    public JwtCookies(JwtTokens tokens, CookieCsrfTokenRepository csrf,
            @Value("${app.auth.cookie-secure:false}") boolean secure) {
        this.tokens = tokens;
        this.csrf = csrf;
        this.secure = secure;
    }

    public void issue(RefreshTokens.Grant grant, HttpServletRequest request, HttpServletResponse response) {
        var authenticated_user = grant.user();
        refreshCookie(response, grant.token(),
                Math.max(0, Duration.between(Instant.now(), grant.expiresAt()).toSeconds()));
        write(response, tokens.issue(authenticated_user), Math.max(0, Duration.between(Instant.now(), authenticated_user.expiresAt()).toSeconds()));
        // Rotate CSRF state with the session credentials; clients must fetch a fresh token before writing.
        csrf.saveToken(null, request, response);

    }

    public void clear(HttpServletRequest request, HttpServletResponse response) {
        refreshCookie(response, "", 0);
        write(response, "", 0);
        csrf.saveToken(null, request, response);
    }

    public String refreshToken(HttpServletRequest request) {
        if (request.getCookies() != null)
            for (var cookie : request.getCookies())
                if (REFRESH_NAME.equals(cookie.getName()))
                    return cookie.getValue();
        return null;
    }

    private void refreshCookie(HttpServletResponse response, String token, long seconds) {
        response.addHeader(HttpHeaders.SET_COOKIE,
                ResponseCookie.from(REFRESH_NAME, token).httpOnly(true).secure(secure)
                        .sameSite("Lax").path(ApiPaths.API_V1_AUTH).maxAge(seconds).build().toString());
    }

    private void write(HttpServletResponse response, String token, long seconds) {
        response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(NAME, token).httpOnly(true).secure(secure)
                .sameSite("Lax").path(ApiPaths.API_V1).maxAge(seconds).build().toString());
    }
}
