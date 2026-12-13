package com.barbrelay.contracts.messaging;

import java.net.URI;
import java.time.Instant;
import java.util.UUID;

/** Accepted destination snapshot; automatic retries retain the delivery identity and use new message IDs. */
public record DeliveryCommand(
        int schemaVersion,
        UUID messageId,
        UUID deliveryId,
        UUID eventId,
        UUID applicationId,
        UUID endpointId,
        String eventType,
        String url,
        String body,
        String signingSecretEncrypted,
        int signingSecretVersion,
        int rateLimitPerSecond,
        int concurrencyLimit,
        int timeoutMs,
        int maxAttempts,
        int attemptNumber,
        Instant createdAt,
        UUID replayOfId,
        Instant expiresAt) {
    public DeliveryCommand {
        // Legacy dispatches retain a deterministic deadline based on original acceptance.
        if (schemaVersion == 1 && expiresAt == null && createdAt != null) expiresAt = createdAt.plusSeconds(86400);
    }

    public DeliveryCommand(int schemaVersion, UUID messageId, UUID deliveryId, UUID eventId,
            UUID applicationId, UUID endpointId, String eventType, String url, String body,
            String signingSecretEncrypted, int signingSecretVersion, int rateLimitPerSecond,
            int concurrencyLimit, int timeoutMs, int maxAttempts, int attemptNumber, Instant createdAt, UUID replayOfId) {
        this(schemaVersion, messageId, deliveryId, eventId, applicationId, endpointId, eventType, url, body,
                signingSecretEncrypted, signingSecretVersion, rateLimitPerSecond, concurrencyLimit, timeoutMs,
                maxAttempts, attemptNumber, createdAt, replayOfId, createdAt == null ? null : createdAt.plusSeconds(86400));
    }
    public DeliveryCommand(
            int schemaVersion,
            UUID messageId,
            UUID deliveryId,
            UUID eventId,
            UUID applicationId,
            UUID endpointId,
            String eventType,
            String url,
            String body,
            String signingSecretEncrypted,
            int signingSecretVersion,
            int rateLimitPerSecond,
            int concurrencyLimit,
            int timeoutMs,
            int maxAttempts,
            int attemptNumber,
            Instant createdAt) {
        this(
                schemaVersion,
                messageId,
                deliveryId,
                eventId,
                applicationId,
                endpointId,
                eventType,
                url,
                body,
                signingSecretEncrypted,
                signingSecretVersion,
                rateLimitPerSecond,
                concurrencyLimit,
                timeoutMs,
                maxAttempts,
                attemptNumber,
                createdAt,
                null);
    }

    public void validate() {
        if ((schemaVersion != 1 && schemaVersion != 2)
                || expiresAt == null
                || createdAt != null && !expiresAt.isAfter(createdAt)
                || messageId == null
                || deliveryId == null
                || eventId == null
                || applicationId == null
                || endpointId == null
                || createdAt == null
                || eventType == null
                || !eventType.matches("[a-zA-Z0-9_.-]{1,120}")
                || body == null
                || body.isBlank()
                || body.length() > 1100000
                || signingSecretEncrypted == null
                || signingSecretEncrypted.isBlank()
                || signingSecretEncrypted.length() > 4096
                || signingSecretVersion < 1
                || rateLimitPerSecond < 1
                || rateLimitPerSecond > 100000
                || concurrencyLimit < 1
                || concurrencyLimit > 1000
                || timeoutMs < 100
                || timeoutMs > 60000
                || maxAttempts < 1
                || maxAttempts > 20
                || attemptNumber < 1
                || attemptNumber > maxAttempts
                || url == null) {
            throw new IllegalArgumentException("Invalid delivery command");
        }
        var target = URI.create(url);
        if (!("https".equalsIgnoreCase(target.getScheme())
                || "http".equalsIgnoreCase(target.getScheme()))
                || target.getHost() == null
                || target.getUserInfo() != null
                || target.getFragment() != null) {
            throw new IllegalArgumentException("Invalid delivery URL");
        }
    }

    public DeliveryCommand forAttempt(int number) {
        return new DeliveryCommand(
                schemaVersion,
                UUID.randomUUID(),
                deliveryId,
                eventId,
                applicationId,
                endpointId,
                eventType,
                url,
                body,
                signingSecretEncrypted,
                signingSecretVersion,
                rateLimitPerSecond,
                concurrencyLimit,
                timeoutMs,
                maxAttempts,
                number,
                createdAt,
                replayOfId, expiresAt);
    }

    public DeliveryCommand withExpiresAt(Instant deadline) {
        return new DeliveryCommand(2, messageId, deliveryId, eventId, applicationId, endpointId, eventType, url, body,
                signingSecretEncrypted, signingSecretVersion, rateLimitPerSecond, concurrencyLimit, timeoutMs,
                maxAttempts, attemptNumber, createdAt, replayOfId, deadline);
    }

    @Override
    public String toString() {
        return "DeliveryCommand[deliveryId=" + deliveryId + ", attempt=" + attemptNumber + "]";
    }
}
