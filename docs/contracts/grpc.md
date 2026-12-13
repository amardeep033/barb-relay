# gRPC contract

[Contracts overview](../contracts.md) · [Project overview](../../README.md)

## Delivery status feed

The source is [completions.proto](../../barb-relay-contracts/src/main/proto/completions.proto). The service is `barbrelay.completions.v1.CompletionFeed/ListCompletions`.

Requests contain `after`, `after_id` and `size`. Results are the latest cumulative status snapshots, including `RETRY_SCHEDULED`, ordered strictly after the `(updated_at, id)` cursor, with a maximum page size of 20. Core supplies the internal bearer token in gRPC authorization metadata and applies a request deadline.

## Request

| Field | Representation | Requirement |
| --- | --- | --- |
| `after` | ISO-8601 instant string | Parseable and not before the Unix epoch |
| `after_id` | UUID string | Delivery identity used to break timestamp ties |
| `size` | Integer | Between 1 and 20 inclusive |

The operation is unary. `CompletionPage.items` contains status-schema-v4 snapshots with full attempt history, `next_attempt_at` for scheduled retries, and optional `max_attempts` (additive protobuf field 15). Legacy terminal schemas 2/3 remain accepted. The existing RPC/package names remain unchanged for wire compatibility.

## Ordering and checkpoint ownership

Delivery returns current snapshots strictly after `(updated_at, id)` in ascending order. A delivery can appear again after a later attempt changes its status timestamp. A single statement reads each snapshot and its cumulative attempt history consistently. Core validates ordering and page bounds. Every attempt/control transition assigns a strictly increasing database timestamp while holding the shared advisory transaction lock until commit; no late commit can appear behind an advanced cursor. Deferrals and claim-only changes do not move this cursor.

Core uses the new `barb-relay-delivery-status` checkpoint, initially at epoch, so upgrades scan existing nonterminal progress too. Its legacy SQL timestamp column remains named `finalized_at`, but now stores the feed status timestamp. Core applies each page and its checkpoint within one database transaction. A short or empty page ends that reconciliation pass; a full page may be followed by another page. The feed is read-only and does not acknowledge or delete RabbitMQ messages.

## Authentication and transport

Authorization metadata has the form `authorization: Bearer <internal-token>`. Both services must use the same configured internal credential. Core's default per-call deadline is 10 seconds and its maximum inbound message size is 8 MiB.

The listener defaults to loopback port 9092. Both client and server require TLS for non-loopback operation; server certificates and client trust must be configured for container-to-container or remote deployment.

## Status mapping

| Result | gRPC status |
| --- | --- |
| Invalid or missing internal credential | `UNAUTHENTICATED` |
| Invalid timestamp, UUID or page size | `INVALID_ARGUMENT` |
| Unhandled service failure | `INTERNAL` |
| Client deadline expires | Client observes deadline failure; Core does not advance the failed page checkpoint |

The Protobuf package is versioned as `barbrelay.completions.v1`. Protobuf API version and completion payload schema version identify different boundaries. Future changes must preserve field-number compatibility and avoid reusing removed field numbers.

## Implementation

- [Core completion client](../../barb-relay-core/src/main/java/com/barbrelay/core/delivery/client/DeliveryCompletionClient.java)
- [Delivery completion controller](../../barb-relay-delivery/src/main/java/com/barbrelay/delivery/delivery/CompletionController.java)
- [Delivery completion service](../../barb-relay-delivery/src/main/java/com/barbrelay/delivery/delivery/CompletionService.java)
