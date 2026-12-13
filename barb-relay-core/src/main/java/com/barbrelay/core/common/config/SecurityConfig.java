package com.barbrelay.core.common.config;

import com.barbrelay.core.common.ApiPaths;
import com.barbrelay.contracts.http.HttpHeaderNames;
import org.springframework.http.HttpHeaders;
import com.barbrelay.core.auth.JwtAuthenticationFilter;
import com.barbrelay.core.auth.JwtTokens;
import com.barbrelay.core.apikey.ApiKeyAuthenticationFilter;
import com.barbrelay.core.apikey.ApiKeyService;
import com.barbrelay.core.ingress.IncomingRequestContext;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.*;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfException;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {
    @Bean

    SecurityFilterChain security(HttpSecurity http, JwtTokens tokens, CookieCsrfTokenRepository csrf, ApiKeyService keys) throws Exception {
        http.sessionManagement(sessionManagement -> sessionManagement.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .formLogin(formLogin -> formLogin.disable())
                .httpBasic(httpBasic -> httpBasic.disable())
                .logout(logout -> logout.disable())
                .requestCache(requestCache -> requestCache.disable())
                .csrf(csrfConfigurer -> csrfConfigurer.csrfTokenRepository(csrf).ignoringRequestMatchers(SecurityConfig::keyRequest))
                .authorizeHttpRequests(authorization -> authorization
                        .requestMatchers("/error").permitAll()
                        .requestMatchers(HttpMethod.POST, ApiPaths.API_V1_USERS, ApiPaths.API_V1_AUTH_LOGIN, ApiPaths.API_V1_AUTH_LOGOUT,ApiPaths.API_V1_AUTH_REFRESH).permitAll()
                        .requestMatchers(HttpMethod.GET, ApiPaths.API_V1_AUTH_CSRF).permitAll()
                        .requestMatchers(SecurityConfig::keyRequest).authenticated()
                        .anyRequest().authenticated())
                .exceptionHandling(exceptionHandling -> exceptionHandling.authenticationEntryPoint((filterRequest, filterResponse, error) -> {
                    filterResponse.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
                    problem(filterResponse, 401, "Please sign in to continue.");
                })
                .accessDeniedHandler((filterRequest, filterResponse, error) -> {
                    IncomingRequestContext.reason(filterRequest, error instanceof CsrfException
                            ? IncomingRequestContext.Reason.CSRF_REJECTED
                            : IncomingRequestContext.Reason.FORBIDDEN);
                    problem(filterResponse, 403, "You do not have access to this resource.");
                }))

                .addFilterBefore(new JwtAuthenticationFilter(tokens), UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(new ApiKeyAuthenticationFilter(keys), JwtAuthenticationFilter.class);
        return http.build();
    }

    public static boolean keyRequest(HttpServletRequest request) {
        String api_key = request.getHeader(HttpHeaderNames.API_KEY), path = request.getRequestURI(), method = request.getMethod();
        if (api_key == null)
            return false;
        String root = ApiPaths.API_V1_APPLICATIONS_APPLICATION_ID.replace("{applicationId}", "[0-9a-fA-F-]{36}");
        return (method.equals("GET") && path
                .matches(root + "/(events(?:/[0-9a-fA-F-]{36})?|deliveries(?:/[0-9a-fA-F-]{36})?|activity-summary)"))
                || (method.equals("POST") && path.matches(root + "/(events|deliveries/[0-9a-fA-F-]{36}/(?:replay|cancel)|deliveries/cancel)"));
    }

    public static void problem(HttpServletResponse response, int status, String detail) throws IOException {
        response.setStatus(status);
        response.setContentType("application/problem+json");
        response.getWriter().write("{\"status\":" + status + ",\"detail\":\"" + detail + "\"}");
    }

    @Bean
    UserDetailsService noBasicLogin() {
        return username -> {
            throw new UsernameNotFoundException("Use dashboard login");
        };
    }

    @Bean
    CookieCsrfTokenRepository csrfRepository(@Value("${app.auth.cookie-secure:false}") boolean secure) {
        var repository = new CookieCsrfTokenRepository();
        repository.setCookiePath(ApiPaths.API_V1);
        repository.setCookieCustomizer(cookie -> cookie.httpOnly(true).secure(secure).sameSite("Lax"));
        return repository;
    }

    public static boolean publicAuth(HttpServletRequest request) {
        String path = request.getRequestURI();
        return (request.getMethod().equals("GET") && path.equals(ApiPaths.API_V1_AUTH_CSRF))
                || (request.getMethod().equals("POST")
                        && Set.of(ApiPaths.API_V1_USERS, ApiPaths.API_V1_AUTH_LOGIN, ApiPaths.API_V1_AUTH_LOGOUT, ApiPaths.API_V1_AUTH_REFRESH)
                                .contains(path));
    }

}
