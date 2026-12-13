package com.barbrelay.core.monitoring.dto;

import java.time.Instant;
import java.util.UUID;

public record DeliverySummary(UUID id, UUID eventId, UUID endpointId, String eventType, String endpointUrl,
        String status, int attemptCount, Integer httpStatus, String error,
        Instant createdAt, Instant updatedAt, UUID replayOfId, UUID replayId, boolean canReplay,
        String replayReason, boolean cancellationRequested, Integer maxAttempts, Instant nextAttemptAt) {
    public DeliverySummary(UUID id, UUID eventId, UUID endpointId, String eventType, String endpointUrl,
            String status, int attemptCount, Integer httpStatus, String error, Instant createdAt, Instant updatedAt,
            UUID replayOfId, UUID replayId, boolean canReplay, String replayReason, boolean cancellationRequested) {
        this(id, eventId, endpointId, eventType, endpointUrl, status, attemptCount, httpStatus, error, createdAt,
                updatedAt, replayOfId, replayId, canReplay, replayReason, cancellationRequested, null, null);
    }
    public DeliverySummary(UUID id, UUID eventId, UUID endpointId, String eventType, String endpointUrl,
            String status, int attemptCount, Integer httpStatus, String error, Instant createdAt, Instant updatedAt,
            UUID replayOfId, UUID replayId, boolean canReplay, String replayReason) {
        this(id, eventId, endpointId, eventType, endpointUrl, status, attemptCount, httpStatus, error,
                createdAt, updatedAt, replayOfId, replayId, canReplay, replayReason, false);
    }
}
