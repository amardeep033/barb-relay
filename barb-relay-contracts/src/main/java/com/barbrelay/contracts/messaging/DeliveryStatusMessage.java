package com.barbrelay.contracts.messaging;

import java.time.Instant;
import java.util.*;

/** Committed, cumulative delivery snapshot; later sequences include every recorded HTTP attempt. */
public record DeliveryStatusMessage(int schemaVersion, UUID messageId, UUID deliveryId, UUID eventId,
        UUID applicationId, UUID endpointId, String status, int attemptCount, long sequence,
        Integer httpStatus, String error, Instant nextAttemptAt, Instant updatedAt, List<Attempt> attempts, Integer maxAttempts) {
    /** Read legacy terminal snapshots while previously queued messages drain. */
    public DeliveryStatusMessage(int schemaVersion, UUID messageId, UUID deliveryId, UUID eventId,
            UUID applicationId, UUID endpointId, String status, int attemptCount, long sequence,
            Integer httpStatus, String error, Instant nextAttemptAt, Instant updatedAt, List<Attempt> attempts) {
        this(schemaVersion, messageId, deliveryId, eventId, applicationId, endpointId, status, attemptCount,
                sequence, httpStatus, error, nextAttemptAt, updatedAt, attempts, null);
    }
    public void validate() {
        boolean retry = schemaVersion == 4 && DeliveryStates.RETRY_SCHEDULED.equals(status);
        if ((schemaVersion != 2 && schemaVersion != 3 && schemaVersion != 4) || messageId == null || deliveryId == null || eventId == null || applicationId == null
                || endpointId == null
                || updatedAt == null || sequence < 1 || attemptCount < (schemaVersion == 2 ? 1 : 0) || attemptCount > 20
                || retry && (attemptCount < 1 || nextAttemptAt == null)
                || !retry && nextAttemptAt != null
                || schemaVersion == 4 && (maxAttempts == null || maxAttempts < 1 || maxAttempts > 20
                    || attemptCount > maxAttempts || retry && attemptCount >= maxAttempts)
                || status == null || !retry && !DeliveryStates.terminal(status)
                || schemaVersion == 2 && DeliveryStates.CANCELLED.equals(status)
                || !validHttp(httpStatus) || error != null && error.length() > 1000
                || attempts == null || attempts.size() != attemptCount)
            throw new IllegalArgumentException("Invalid delivery status snapshot");

        for (int attemptIndex = 0; attemptIndex < attempts.size(); attemptIndex++) {
            var attempt = attempts.get(attemptIndex);
            if (attempt == null || attempt.attemptNumber() != attemptIndex + 1 || attempt.startedAt() == null || attempt.completedAt() == null
                    || attempt.completedAt().isBefore(attempt.startedAt()) || !validHttp(attempt.httpStatus())
                    || attempt.responseBody() != null && attempt.responseBody().length() > 4096
                    || attempt.contentType() != null && attempt.contentType().length() > 256
                    || attempt.error() != null && attempt.error().length() > 1000)
                throw new IllegalArgumentException("Invalid delivery attempt");
        }

        boolean controlled = schemaVersion >= 3 && (
                DeliveryStates.DEAD.equals(status) && DeliveryStates.DELIVERY_EXPIRED.equals(error)
                || DeliveryStates.CANCELLED.equals(status) && DeliveryStates.USER_CANCELLED.equals(error));
        if (DeliveryStates.CANCELLED.equals(status) && !controlled)
            throw new IllegalArgumentException("Cancellation requires an explicit terminal reason");
        if (attemptCount == 0) {
            if (!controlled || httpStatus != null) throw new IllegalArgumentException("Invalid zero-attempt terminal outcome");
            return;
        }
        var last = attempts.getLast();
        if (retry && (nextAttemptAt.isBefore(last.completedAt()) || httpStatus != null && httpStatus >= 200 && httpStatus < 300))
            throw new IllegalArgumentException("Retry does not match its failed attempt");
        if (!Objects.equals(httpStatus, last.httpStatus()) || !controlled && !Objects.equals(error, last.error())
                || status.equals(DeliveryStates.SUCCEEDED)
                        && (error != null || httpStatus == null || httpStatus < 200 || httpStatus >= 300)
                || status.equals(DeliveryStates.DEAD) && !controlled && error == null && httpStatus != null && httpStatus >= 200
                        && httpStatus < 300)
            throw new IllegalArgumentException("Completion does not match its final attempt");
    }

    public record Attempt(int attemptNumber, Integer httpStatus, String error, Instant startedAt,
            Instant completedAt, String responseBody, String contentType, boolean responseTruncated) {
    }

    private static boolean validHttp(Integer value) {
        return value == null || value >= 100 && value <= 599;
    }
}
