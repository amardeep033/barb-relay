package com.barbrelay.delivery.delivery.client;

import com.barbrelay.contracts.http.HttpHeaderNames;
import com.barbrelay.delivery.common.crypto.SigningSecrets;
import com.barbrelay.delivery.delivery.dto.WebhookResult;
import com.barbrelay.contracts.messaging.DeliveryCommand;
import jakarta.annotation.PreDestroy;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

@Component
public class WebhookSender implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(WebhookSender.class);
    private final MeterRegistry meters;

    // Isolate blocking I/O so the caller can enforce the request deadline and initiate cancellation.
    private final ExecutorService requests = Executors.newVirtualThreadPerTaskExecutor();
    private final SigningSecrets secrets;
    private final PublicDestinationResolver resolver;
    private final CloseableHttpClient client;

    @Autowired
    public WebhookSender(SigningSecrets secrets, @Value("${app.webhook.allow-loopback:false}") boolean allowLoopback,
            MeterRegistry meters) {
        this(secrets, new PublicDestinationResolver(allowLoopback), meters);
    }

    WebhookSender(SigningSecrets secrets, boolean allowLoopback) {
        this(secrets, new PublicDestinationResolver(allowLoopback), new SimpleMeterRegistry());
    }

    WebhookSender(SigningSecrets secrets, PublicDestinationResolver resolver) {
        this(secrets, resolver, new SimpleMeterRegistry());
    }

    WebhookSender(SigningSecrets secrets, PublicDestinationResolver resolver, MeterRegistry meters) {
        this.meters = meters;
        this.secrets = secrets;
        this.resolver = resolver;
        var manager = PoolingHttpClientConnectionManagerBuilder.create().setDnsResolver(resolver)
                .setDefaultConnectionConfig(ConnectionConfig.custom()
                        .setConnectTimeout(5, TimeUnit.SECONDS).build())
                .build();
        this.client = HttpClients.custom().setConnectionManager(manager)
                .setConnectionReuseStrategy((request, response, context) -> false)
                .disableRedirectHandling().disableAutomaticRetries().disableCookieManagement()
                .disableContentCompression().build();
    }

    @WithSpan("webhook.attempt")
    public WebhookResult send(DeliveryCommand command, int attempt) throws InterruptedException {
        var sample = Timer.start(meters);
        Span span = Span.current();
        span.setAttribute("barb_relay.event.id", command.eventId().toString());
        span.setAttribute("barb_relay.delivery.id", command.deliveryId().toString());
        span.setAttribute("barb_relay.application.id", command.applicationId().toString());
        span.setAttribute("barb_relay.endpoint.id", command.endpointId().toString());
        span.setAttribute("barb_relay.attempt.number", attempt);
        String outcome = "internal_error", statusClass = "none";
        Integer httpStatus = null;
        try {
            var result = sendAttempt(command, attempt);
            outcome = outcome(result);
            httpStatus = result.httpStatus();
            if (result.httpStatus() != null) statusClass = result.httpStatus() / 100 + "xx";
            return result;
        } catch (InterruptedException ex) {
            outcome = "interrupted";
            throw ex;
        } finally {
            long durationNanos = sample.stop(Timer.builder("barb_relay.webhook.attempt.duration")
                    .description("Business webhook attempt including policy, signing and HTTP completion")
                    .tags("outcome", outcome, "status_class", statusClass)
                    .publishPercentileHistogram().register(meters));
            span.setAttribute("barb_relay.outcome", outcome);
            if (!outcome.equals("success")) {
                span.setStatus(StatusCode.ERROR, outcome);
            }
            var message = outcome.equals("success") ? log.atInfo() : log.atWarn();
            message.addKeyValue("event", "webhook.attempt.completed")
                    .addKeyValue("event_id", command.eventId())
                    .addKeyValue("delivery_id", command.deliveryId())
                    .addKeyValue("application_id", command.applicationId())
                    .addKeyValue("endpoint_id", command.endpointId())
                    .addKeyValue("attempt_number", attempt)
                    .addKeyValue("outcome", outcome)
                    .addKeyValue("http_status", httpStatus)
                    .addKeyValue("duration_ms", durationNanos / 1_000_000.0)
                    .log("Webhook attempt completed");
        }
    }

    private static String outcome(WebhookResult result) {
        if (result.succeeded()) return "success";
        String error = result.error() == null ? "" : result.error();
        if (error.contains("timed out")) return "timeout";
        if (error.equals("Webhook destination is not allowed")) return "destination_policy";
        if (error.equals("Signing secret unavailable")) return "signing_failure";
        if (error.startsWith("HTTP ")) return "http_failure";
        return "network_failure";
    }

    private WebhookResult sendAttempt(DeliveryCommand command, int attempt) throws InterruptedException {
        Instant started = Instant.now();
        URI uri;
        try {
            uri = URI.create(command.url());
            resolver.validateLiteral(uri);
        } catch (IllegalArgumentException | PublicDestinationResolver.BlockedDestinationException ex) {
            return new WebhookResult(null, "Webhook destination is not allowed", false, started, Instant.now());
        } catch (IOException ex) {
            return new WebhookResult(null, "Destination resolution failed", true, started, Instant.now());
        }
        String signature;
        try {
            signature = secrets.signature(command.signingSecretEncrypted(), command.endpointId(), command.deliveryId(), started.getEpochSecond(), command.body());
        } catch (IllegalStateException ex) {
            return new WebhookResult(null, "Signing secret unavailable", false, started, Instant.now());
        }
        var request = new HttpPost(uri);
        request.setConfig(RequestConfig.custom()
                .setConnectionRequestTimeout(command.timeoutMs(), TimeUnit.MILLISECONDS)
                .setResponseTimeout(command.timeoutMs(), TimeUnit.MILLISECONDS).build());
        request.setHeader(HttpHeaders.USER_AGENT, "BarbRelay/0.1");
        request.setHeader(HttpHeaderNames.WEBHOOK_ID, command.deliveryId().toString());
        request.setHeader(HttpHeaderNames.WEBHOOK_TIMESTAMP, Long.toString(started.getEpochSecond()));

        request.setHeader(HttpHeaderNames.WEBHOOK_SIGNATURE, signature);
        request.setHeader(HttpHeaderNames.IDEMPOTENCY_KEY, command.deliveryId().toString());
        request.setHeader(HttpHeaderNames.EVENT_ID, command.eventId().toString());
        request.setHeader(HttpHeaderNames.EVENT_TYPE, command.eventType());
        request.setHeader(HttpHeaderNames.ATTEMPT, Integer.toString(attempt));

        request.setEntity(new StringEntity(command.body(), ContentType.APPLICATION_JSON));
        var responseStatus = new AtomicReference<Integer>();
        var responseType = new AtomicReference<String>();
        Future<WebhookResult> future = requests.submit(() -> {
            try (var response = client.executeOpen(null, request, null)) {
                int code = response.getCode();
                responseStatus.set(code);
                var header = response.getFirstHeader(HttpHeaders.CONTENT_TYPE);
                String contentType = header == null ? "" : header.getValue();
                contentType = contentType.substring(0, Math.min(256, contentType.length()));
                responseType.set(contentType);
                String preview = null;
                boolean truncated = false;
                var entity = response.getEntity();
                if (entity != null && (contentType.isEmpty() || contentType.startsWith("text/")
                        || contentType.contains("json") || contentType.contains("xml"))) {
                    // Read one extra byte to detect truncation while bounding retained response data.
                    byte[] bytes = entity.getContent().readNBytes(4097);
                    truncated = bytes.length > 4096;
                    preview = new String(Arrays.copyOf(bytes, Math.min(4096, bytes.length)), StandardCharsets.UTF_8);
                }
                return new WebhookResult(code, code >= 200 && code < 300 ? null : "HTTP " + code,
                        retryable(code), started, Instant.now(), preview, contentType, truncated);
            }
        });
        try {
            // Bound network execution, including connection acquisition and response-body reads.
            return future.get(command.timeoutMs(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException ex) {
            // Cancellation is best effort; report pending work so the endpoint permit remains leased.
            request.cancel();
            future.cancel(true);
            return new WebhookResult(responseStatus.get(), responseStatus.get() == null ? "Request timed out" : "Response read timed out",
                    true, started, Instant.now(), null, responseType.get(), false, true);
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            while (cause != null) {
                if (cause instanceof PublicDestinationResolver.BlockedDestinationException)
                    return new WebhookResult(null, "Webhook destination is not allowed", false, started, Instant.now());
                cause = cause.getCause();
            }
            if (responseStatus.get() != null)
                return new WebhookResult(responseStatus.get(), "Response read failed", true, started,
                        Instant.now(), null, responseType.get(), false);
            return new WebhookResult(null, "Webhook request failed", true, started, Instant.now());
        } catch (InterruptedException ex) {
            request.cancel();
            future.cancel(true);
            throw ex;
        }
    }

    public static boolean retryable(int status) {
        return status == 408 || status == 425 || status == 429 || status >= 500;
    }

    @PreDestroy
    @Override
    public void close() throws IOException {
        client.close();
        requests.close();
    }
}
