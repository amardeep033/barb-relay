package com.barbrelay.delivery.delivery.client;

import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.InetAddress;
import java.util.Set;
import java.util.stream.Collectors;
import com.barbrelay.delivery.common.crypto.SigningSecrets;
import com.barbrelay.contracts.messaging.DeliveryCommand;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class WebhookSenderTest {
    HttpServer server;
    WebhookSender sender;
    SigningSecrets secrets;
    AtomicInteger calls;

    SimpleMeterRegistry meters;
    @BeforeEach void setup() throws Exception {
        calls = new AtomicInteger();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", exchange -> {
            calls.incrementAndGet();
            assertEquals("v1,test", exchange.getRequestHeaders().getFirst("webhook-signature"));
            byte[] body = "x".repeat(9000).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().add("Location", "http://127.0.0.1:" + server.getAddress().getPort() + "/hook");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/failure", exchange -> {
            byte[] body = "unavailable".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/plain");
            exchange.sendResponseHeaders(503, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/slow", exchange -> {
            try { Thread.sleep(1000); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            exchange.close();
        });
        server.createContext("/slow-body", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "text/plain");
            exchange.sendResponseHeaders(200, 1);
            try { Thread.sleep(500); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            try { exchange.getResponseBody().write('x'); } catch (IOException ignored) { }
            exchange.close();
        });
        server.start();
        secrets = mock(SigningSecrets.class);
        meters = new SimpleMeterRegistry();
        sender = new WebhookSender(secrets, new PublicDestinationResolver(true), meters);
    }
    @AfterEach void close() throws Exception { sender.close(); server.stop(0); meters.close(); }

    @Test void sendsToExplicitLocalTestReceiverAndBoundsPreview() throws Exception {
        when(secrets.signature(any(), any(), any(), anyLong(), any())).thenReturn("v1,test");
        var result = sender.send(command(url("/hook")), 1);
        assertTrue(result.succeeded());
        assertTrue(result.responseTruncated());
        assertEquals(4096, result.responseBody().length());
        assertEquals(1, calls.get());
    }
    @Test void attemptTimerSeparatesOutcomesWithoutBusinessIdLabels() throws Exception {
        when(secrets.signature(any(), any(), any(), anyLong(), any())).thenReturn("v1,test");
        assertTrue(sender.send(command(url("/hook")), 1).succeeded());
        assertFalse(sender.send(command(url("/failure")), 1).succeeded());
        assertEquals(1, meters.get("barb_relay.webhook.attempt.duration").tags("outcome", "success", "status_class", "2xx").timer().count());
        assertEquals(1, meters.get("barb_relay.webhook.attempt.duration").tags("outcome", "http_failure", "status_class", "5xx").timer().count());
        for (var meter : meters.getMeters())
            assertEquals(Set.of("outcome", "status_class"), meter.getId().getTags().stream()
                    .map(Tag::getKey).collect(Collectors.toSet()));
    }

    @Test void neverFollowsRedirects() throws Exception {
        when(secrets.signature(any(), any(), any(), anyLong(), any())).thenReturn("v1,test");
        var result = sender.send(command(url("/redirect")), 1);
        assertEquals(302, result.httpStatus());
        assertFalse(result.retryable());
        assertEquals(0, calls.get());
    }
    @Test void blocksLoopbackByDefaultBeforeSending() throws Exception {
        try (var secure = new WebhookSender(secrets, false)) {
            var result = secure.send(command(url("/hook")), 1);
            assertFalse(result.retryable());
            assertEquals("Webhook destination is not allowed", result.error());
            assertEquals(0, calls.get());
            verifyNoInteractions(secrets);
        }
    }
    @Test void blocksDnsAnswerAtConnectionTime() throws Exception {
        var resolver = new PublicDestinationResolver(false,
                host -> new InetAddress[] {InetAddress.getByName("127.0.0.1")});
        try (var secure = new WebhookSender(secrets, resolver)) {
            when(secrets.signature(any(), any(), any(), anyLong(), any())).thenReturn("v1,test");
            var result = secure.send(command("https://attacker.test/hook"), 1);
            assertFalse(result.retryable());
            assertEquals("Webhook destination is not allowed", result.error());
            assertEquals(0, calls.get());
        }
    }
    @Test void resolvesForEveryAttemptInsteadOfReusingConnection() throws Exception {
        var resolutions = new AtomicInteger();
        var resolver = new PublicDestinationResolver(true, host -> {
            resolutions.incrementAndGet();
            return new InetAddress[] {InetAddress.getByName("127.0.0.1")};
        });
        try (var secured = new WebhookSender(secrets, resolver)) {
            when(secrets.signature(any(), any(), any(), anyLong(), any())).thenReturn("v1,test");
            assertTrue(secured.send(command(url("/hook")), 1).succeeded());
            assertTrue(secured.send(command(url("/hook")), 2).succeeded());
            assertEquals(2, resolutions.get());
        }
    }
    @Test void serverFailureKeepsRetryAndPreviewBehavior() throws Exception {
        when(secrets.signature(any(), any(), any(), anyLong(), any())).thenReturn("v1,test");
        var result = sender.send(command(url("/failure")), 1);
        assertTrue(result.retryable());
        assertEquals(503, result.httpStatus());
        assertEquals("unavailable", result.responseBody());
    }
    @Test void timeoutCoversEntireRequest() throws Exception {
        when(secrets.signature(any(), any(), any(), anyLong(), any())).thenReturn("v1,test");
        assertTimeout(url("/slow"));
    }
    @Test void timeoutAlsoCoversResponseBody() throws Exception {
        when(secrets.signature(any(), any(), any(), anyLong(), any())).thenReturn("v1,test");
        assertTimeout(url("/slow-body"));
    }
    private void assertTimeout(String url) throws Exception {
        var original = command(url);
        var shortTimeout = new DeliveryCommand(original.schemaVersion(), original.messageId(), original.deliveryId(),
                original.eventId(), original.applicationId(), original.endpointId(), original.eventType(), original.url(),
                original.body(), original.signingSecretEncrypted(), original.signingSecretVersion(),
                original.rateLimitPerSecond(), original.concurrencyLimit(), 100, original.maxAttempts(),
                original.attemptNumber(), original.createdAt());
        long started = System.nanoTime();
        var result = sender.send(shortTimeout, 1);
        assertTrue(result.retryable());
        assertFalse(result.succeeded());
        assertTrue((System.nanoTime() - started) / 1_000_000 < 900);
    }
    private String url(String path) { return "http://127.0.0.1:" + server.getAddress().getPort() + path; }
    private DeliveryCommand command(String url) {
        return new DeliveryCommand(1, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "order.created", url, "{}", "encrypted", 1, 10, 4, 2000, 2, 1, Instant.now());
    }
}
