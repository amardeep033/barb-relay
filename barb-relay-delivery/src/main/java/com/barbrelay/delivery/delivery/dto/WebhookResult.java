package com.barbrelay.delivery.delivery.dto;

import java.time.Instant;

public record WebhookResult(
        Integer httpStatus,
        String error,
        boolean retryable,
        Instant startedAt,
        Instant completedAt,
        String responseBody,
        String contentType,
        boolean responseTruncated,
        boolean cancellationPending) {
    public WebhookResult(Integer status, String error, boolean retryable, Instant started, Instant completed,
            String responseBody, String contentType, boolean responseTruncated) {
        this(status, error, retryable, started, completed, responseBody, contentType, responseTruncated, false);
    }
    public WebhookResult(
            Integer status, String error, boolean retryable, Instant started, Instant completed) {
        this(status, error, retryable, started, completed, null, null, false, false);
    }

    public boolean succeeded() {
        return error == null && httpStatus != null && httpStatus >= 200 && httpStatus < 300;
    }
}
