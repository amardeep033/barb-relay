package com.barbrelay.core.ingress;

import io.opentelemetry.api.trace.Span;
import com.barbrelay.core.common.DomainValues;
import com.barbrelay.core.common.ApiPaths;
import com.barbrelay.contracts.http.HttpHeaderNames;
import com.barbrelay.core.ingress.IncomingRequestContext.Reason;
import com.barbrelay.core.ingress.dto.IncomingRequestEntry;

import com.barbrelay.core.auth.JwtCookies;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import static com.barbrelay.core.ingress.IncomingRequestContext.*;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20) // Run before security so rejected submissions are included in request history.
public class IncomingRequestFilter extends OncePerRequestFilter {
    private static final Pattern PATH = Pattern.compile(ApiPaths.API_V1_APPLICATIONS_APPLICATION_ID_EVENTS.replace("{applicationId}", "([^/]+)") + "/?");
    private static final Logger LOG = LoggerFactory.getLogger(IncomingRequestFilter.class);
    private final IncomingRequestStore store;

    public IncomingRequestFilter(IncomingRequestStore store) {
        this.store = store;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getMethod().equals("POST") || !PATH.matcher(request.getRequestURI()).matches();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var path = PATH.matcher(request.getRequestURI());
        path.matches();
        String requested_app_id = path.group(1);
        if (!requested_app_id.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) {
            requested_app_id = "INVALID_APPLICATION_ID";
        }

        UUID request_id = UUID.randomUUID();
        Instant received = Instant.now();
        long started = System.nanoTime();
        Span.current().setAttribute("barb_relay.request.id", request_id.toString());
        if (!requested_app_id.equals("INVALID_APPLICATION_ID"))
            Span.current().setAttribute("barb_relay.application.id", requested_app_id);
        request.setAttribute(ID, request_id);
        response.setHeader(HttpHeaderNames.REQUEST_ID, request_id.toString());
        boolean failed = true;
        String idempotency_key = request.getHeader(HttpHeaderNames.IDEMPOTENCY_KEY);
        boolean has_key = idempotency_key != null && !idempotency_key.isBlank();

        String auth = request.getHeader(HttpHeaderNames.API_KEY) != null ? DomainValues.API_KEY : hasCookie(request) ? DomainValues.DASHBOARD : DomainValues.NONE;

        // Create the initial audit record before request processing; return 503 if audit storage fails.
        try {
            store.begin(
                    new IncomingRequestEntry(request_id, null, requested_app_id, received, 0, 102, DomainValues.PROCESSING, Reason.PROCESSING.name(),
                            Reason.PROCESSING.message,
                            null, null, auth, has_key, request.getRemoteAddr(), List.of(), null, null, null),
                    request.getHeader(HttpHeaderNames.API_KEY));
        } catch (RuntimeException unavailable) {
            LOG.warn("Unable to initialize incoming request audit ({})", unavailable.getClass().getSimpleName());
            response.setStatus(503);
            response.setContentType("application/problem+json");
            response.getWriter().write("{\"status\":503,\"detail\":\"Unable to record request; please retry later\"}");
            return;
        }

        // Finalize request history even when security or controller processing fails.
        try {
            chain.doFilter(request, response);
            failed = false;
        } finally {
            int status = failed ? 500 : response.getStatus();
            String outcome = status >= 500 ? DomainValues.ERROR : status >= 200 && status < 300 ? DomainValues.ACCEPTED : DomainValues.REJECTED;
            Reason reason = failed ? Reason.SERVER_ERROR
                    : request.getAttribute(REASON) instanceof Reason rejectionReason ? rejectionReason : fallback(status);
            UUID event = outcome.equals(DomainValues.ACCEPTED) && request.getAttribute(EVENT) instanceof UUID value ? value : null;
            @SuppressWarnings("unchecked")
            List<UUID> skipped = request.getAttribute(SKIPPED) instanceof List<?> values ? (List<UUID>) values
                    : List.of();
            try {
                store.append(new IncomingRequestEntry(request_id, null, requested_app_id, received,
                        (System.nanoTime() - started) / 1_000_000, status, outcome,
                        reason.name(), reason.message, event, (String) request.getAttribute(TYPE), auth, has_key,
                        request.getRemoteAddr(), skipped, null, null, (UUID) request.getAttribute(DUPLICATE)));
            } catch (RuntimeException unavailable) {
                LOG.warn("Unable to persist incoming request audit ({})", unavailable.getClass().getSimpleName());
            }
        }
    }

    private boolean hasCookie(HttpServletRequest request) {
        return request.getCookies() != null && Arrays.stream(request.getCookies()).anyMatch(cookie -> cookie.getName().equals(JwtCookies.NAME));
    }
}
