package com.barbrelay.core.apikey;

import com.barbrelay.contracts.http.HttpHeaderNames;
import com.barbrelay.core.common.config.SecurityConfig;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.server.ResponseStatusException;

public class ApiKeyAuthenticationFilter extends OncePerRequestFilter {
    private final ApiKeyService keys;

    public ApiKeyAuthenticationFilter(ApiKeyService keys) {
        this.keys = keys;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (SecurityConfig.keyRequest(request)) {
            try {
                var principal = keys.authenticatePrincipal(request.getHeader(HttpHeaderNames.API_KEY));
                SecurityContextHolder.getContext().setAuthentication(
                        UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of()));
            } catch (ResponseStatusException ex) {
                SecurityContextHolder.clearContext();
                SecurityConfig.problem(response, ex.getStatusCode().value(), "Invalid API key");
                return;
            }
        }
        chain.doFilter(request, response);
    }
}
