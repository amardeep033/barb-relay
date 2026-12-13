# RabbitMQ contract

[Contracts overview](../contracts.md) · [Project overview](../../README.md)

Defines command and completion exchange between Core and Delivery, including retry identity and acknowledgement ownership.

## Dispatch commands

[DeliveryCommand](../../barb-relay-contracts/src/main/java/com/barbrelay/contracts/messaging/DeliveryCommand.java) uses schema version **2** (legacy version 1 remains readable).

It carries message, delivery, event, application and endpoint identities; the event type; destination URL; serialized webhook body; encrypted signing credential and version; delivery limits and timeout; attempt number; creation time; and optional replay linkage.

The command is an accepted snapshot. Automatic retries retain its business configuration and delivery identity, increment the attempt number and allocate a new message ID. Broker redelivery retains the logical message ID.

## Delivery status notifications

[DeliveryStatusMessage](../../barb-relay-contracts/src/main/java/com/barbrelay/contracts/messaging/DeliveryStatusMessage.java) uses schema version **4** (legacy terminal versions 2 and 3 remain readable). It represents `RETRY_SCHEDULED`, `SUCCEEDED`, `DEAD` or `CANCELLED` and carries cumulative attempt history, the monotonic sequence and committed status timestamp, business identities, maximum attempts and a stable status message ID. Only retries carry `nextAttemptAt`; terminal snapshots clear it.

After every HTTP attempt, Delivery atomically persists the attempt, state, status outbox row and any retry command. RabbitMQ and gRPC expose the same snapshot message ID for that sequence. Endpoint deferrals and duplicate commands emit no status update; cancellation and expiration emit terminal updates even with zero attempts. Full history lets a later snapshot repair missed messages without requiring every sequence to arrive.

## Broker routes

| Purpose | Exchange | Routing key | Destination |
| --- | --- | --- | --- |
| Dispatch | `barb-relay.delivery` | `delivery.requested` | `barb-relay.delivery.main` |
| Webhook retry | `barb-relay.retry` | `delivery.retry` | `barb-relay.delivery.retry` |
| Delivery processing retry | `barb-relay.retry` | `delivery.processing.retry` | `barb-relay.delivery.processing.retry` |
| Status update | `barb-relay.status` | `delivery.status.updated` | `barb-relay.status.main` |
| Legacy completion / status retry return | `barb-relay.status` | `delivery.completed` | `barb-relay.status.main` |
| Completion processing retry | `barb-relay.retry` | `status.retry` | `barb-relay.status.retry` |
| Delivery dead letter | `barb-relay.dead` | `delivery.dead` | `barb-relay.delivery.dlq` |
| Completion dead letter | `barb-relay.dead` | `status.dead` | `barb-relay.status.dlq` |

Retry queues use TTL and dead-letter routing to return messages to the relevant main queue. Names, bindings and durability are defined in [RabbitMqTopology](../../barb-relay-contracts/src/main/java/com/barbrelay/contracts/messaging/RabbitMqTopology.java).

## Message properties and ownership

Outbox publication sets JSON content type, persistent delivery mode and the logical outbox ID as AMQP message ID. Message payload identities are validated before domain processing. Producer confirmation and unroutable returns are checked before marking an outbox row published.

| Operation | Identity rule |
| --- | --- |
| Broker redelivery or outbox republish | Preserve logical message and delivery IDs |
| Next automatic webhook attempt | New message ID; same delivery ID and accepted configuration |
| Committed attempt or terminal control | New status message ID per sequence; same identity reused by the gRPC feed |
| Manual replay | New delivery and dispatch message IDs, with original event and replay linkage |

Consumers use manual acknowledgements. Domain processing must commit before acknowledgement. Processing retries publish a confirmed, routed replacement before acknowledging the original; failed publication retains the original for redelivery.

## Retry contract

Webhook retry commands are written through Delivery's outbox. They spend a webhook attempt only when that attempt is actually processed and recorded.

Processing retries preserve the command's attempt number and use the integer `x-processing-retry-count` header. Invalid counts or exhausted budgets cause rejection to the configured dead-letter path. Endpoint rate/concurrency/circuit deferral preserves both retry budgets and uses the processing retry queue.

Retry delays default to 30 seconds. Delivery and status processing budgets default to 10; webhook maximum attempts are part of the accepted destination snapshot. Queue TTL controls the delay, so processing republish clears any per-message expiration. See [ProcessingRetryPublisher](../../barb-relay-contracts/src/main/java/com/barbrelay/contracts/messaging/ProcessingRetryPublisher.java).

## Trace propagation

Both outboxes persist nullable W3C `traceparent` and `tracestate`. The worker restores each row independently into a new span. The agent owns AMQP trace-header injection and extraction; the processing-retry copy preserves existing properties and headers.

## Delivery limits and evolution

Publication and processing are at least once. Confirmation is not atomic with PostgreSQL state updates, and TTL/dead-letter transfer has separate broker delivery-safety limitations. See [reliability](../reliability.md).

Current writers use dispatch version 2 and status version 4; readers retain dispatch-v1 and terminal status-v2/v3 compatibility. The legacy completion binding and existing retry-queue dead-letter routing remain in place so existing queues need not be deleted. Cancellation envelopes use version 1. Changing fields, versions, route names or retry-header semantics requires coordinated compatibility review. Shared code does not by itself establish rolling-upgrade compatibility.

### Lifetime and cancellation contracts

New dispatches carry immutable `expiresAt` (schema 2). Automatic retries retain that deadline; legacy commands derive original `createdAt` + 24 hours. Cancellation uses `DeliveryCancellationCommand` schema 1 (`commandType=CANCEL`, stable `messageId`, nested accepted `delivery` snapshot). Core publishes through its outbox to exchange `barb-relay.delivery`, routing key `delivery.cancel.requested`, queue `barb-relay.delivery.cancel`. The queue is durable and uses the existing delivery DLQ for unrecoverable messages. A dedicated one-consumer listener handles cancellation; transient processing failures reuse the existing processing-retry route, whose consumer also recognizes cancellation envelopes.

Status v3/v4 allows `attemptCount=0` and an empty attempts list only for `DEAD/DELIVERY_EXPIRED` or `CANCELLED/USER_CANCELLED`. HTTP status is absent when no attempt result exists. With prior attempts, the latest actual HTTP status is retained while the terminal `error` can carry the control reason instead of the last attempt error. All terminal transitions retain stable completion message identity across republishing and reconciliation.
