package com.barbrelay.core.common.security;

import com.barbrelay.core.common.ApiPaths;
import com.barbrelay.core.common.config.SecurityConfig;
import com.barbrelay.core.user.RegistrationRateLimiter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.server.ResponseStatusException;

/** Rejects disabled entry points before body parsing, audit insertion, hashing or business writes. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class PublicEntryPointFilter extends OncePerRequestFilter {
    private static final Pattern INGESTION = Pattern.compile("/api/v1/applications/[^/]+/events/?");
    private final RegistrationRateLimiter registrations;
    private final boolean registrationEnabled;
    private final boolean ingestionEnabled;

    public PublicEntryPointFilter(RegistrationRateLimiter registrations,
            @Value("${app.registration.enabled:true}") boolean registrationEnabled,
            @Value("${app.ingestion.enabled:true}") boolean ingestionEnabled) {
        this.registrations = registrations;
        this.registrationEnabled = registrationEnabled;
        this.ingestionEnabled = ingestionEnabled;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if ("POST".equals(request.getMethod())) {
            String path = request.getRequestURI();
            if (ApiPaths.API_V1_USERS.equals(path) || (ApiPaths.API_V1_USERS + "/").equals(path)) {
                if (!registrationEnabled) {
                    reject(response, 503, "Registration is temporarily disabled", 60);
                    return;
                }
                try {
                    // Nginx owns proxy trust. Never read CF/X-Forwarded headers directly here.
                    long retryAfter = registrations.retryAfter(request.getRemoteAddr());
                    if (retryAfter > 0) {
                        reject(response, 429, "Registration rate limit exceeded", retryAfter);
                        return;
                    }
                } catch (ResponseStatusException unavailable) {
                    reject(response, 503, "Registration rate limiter unavailable", 60);
                    return;
                }
            } else if (!ingestionEnabled && INGESTION.matcher(path).matches()) {
                reject(response, 503, "Event ingestion is temporarily disabled", 60);
                return;
            }
        }
        chain.doFilter(request, response);
    }

    private static void reject(HttpServletResponse response, int status, String detail, long retryAfter) throws IOException {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(retryAfter));
        SecurityConfig.problem(response, status, detail);
    }
}
