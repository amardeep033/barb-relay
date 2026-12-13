package com.barbrelay.contracts.http;

public final class HttpHeaderNames {
    public static final String API_KEY = "X-API-Key";
    public static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    public static final String REQUEST_ID = "X-Request-Id";

    public static final String WEBHOOK_ID = "webhook-id";

    public static final String WEBHOOK_TIMESTAMP = "webhook-timestamp";

    public static final String WEBHOOK_SIGNATURE = "webhook-signature";

    public static final String EVENT_ID = "X-Barb-Relay-Event-Id";

    public static final String EVENT_TYPE = "X-Barb-Relay-Event-Type";

    public static final String ATTEMPT = "X-Barb-Relay-Attempt";

    private HttpHeaderNames() {}
}
