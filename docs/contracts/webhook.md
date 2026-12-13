# Webhook contract

[Contracts overview](../contracts.md) · [Project overview](../../README.md)

Delivery sends an HTTP POST containing the accepted event envelope to each subscribed destination. The destination URL, body, signing credential and delivery settings are captured when the command is accepted.

## Body

The JSON envelope has `id`, `type`, `createdAt` and `data` fields. `id` identifies the accepted event. Multiple destination deliveries share this event identity; each delivery has a separate `webhook-id`.

The body is sent as `application/json` with user agent `BarbRelay/0.1`. Signature verification must use the received body bytes without parsing and reserializing the JSON.

## Headers

| Header | Value |
| --- | --- |
| `webhook-id` | Delivery UUID; stable across automatic attempts |
| `Idempotency-Key` | Same delivery UUID |
| `webhook-timestamp` | Attempt start time as Unix seconds |
| `webhook-signature` | `v1,` followed by Base64-encoded HMAC-SHA256 |
| `X-Barb-Relay-Event-Id` | Accepted event UUID |
| `X-Barb-Relay-Event-Type` | Event type name |
| `X-Barb-Relay-Attempt` | Current attempt number |

Header names are defined in [HttpHeaderNames](../../barb-relay-contracts/src/main/java/com/barbrelay/contracts/http/HttpHeaderNames.java).

## Signature

The signing input is UTF-8:

```text
deliveryId.timestamp.body
```

An endpoint signing secret has the form `whsec_<Base64url key>`. Delivery decrypts the saved credential, decodes the 32-byte key and computes HMAC-SHA256. The signature header contains `v1,` followed by the digest in standard Base64.

The receiver should verify the digest in constant time, apply a timestamp freshness policy and deduplicate delivery IDs before repeating side effects. Signing alone does not prevent replay. Keep previous signing credentials available as appropriate for accepted work that still uses an earlier snapshot.

## Outcomes

HTTP 2xx is success. HTTP 408, 425, 429 and 5xx are retryable; network and timeout failures may also be retried. Other HTTP failures are permanent. Retryable outcomes become terminal once the accepted maximum attempt count is exhausted.

An application attempt includes destination checks and signing, so local policy/signing failures can be recorded without an outbound HTTP request. Rate, concurrency and circuit deferrals occur before sending and do not spend an attempt.

No redirects are followed. The destination policy checks actual connection addresses and permits loopback destinations only through an explicit local-development setting.

## Response capture and duplicate delivery

Text-like responses are retained as bounded previews: Delivery reads up to 4097 bytes, retains at most 4096 bytes, and records truncation. Response content type is capped at 256 characters. The request deadline includes connection acquisition and response reading after asynchronous submission; cancellation is best effort.

A timeout can occur after the receiver has completed its side effect. Database rollback or publication recovery can also repeat a request. Automatic retries keep the delivery identity; manual replay creates a new one. Receivers must implement their own durable deduplication.

## Implementation

- [Webhook sender](../../barb-relay-delivery/src/main/java/com/barbrelay/delivery/delivery/client/WebhookSender.java)
- [Signing implementation](../../barb-relay-delivery/src/main/java/com/barbrelay/delivery/common/crypto/SigningSecrets.java)
- [Destination policy](../../barb-relay-delivery/src/main/java/com/barbrelay/delivery/delivery/client/PublicDestinationResolver.java)
