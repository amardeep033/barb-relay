# Architecture

[Project overview](../README.md)

BarbRelay accepts application events and delivers signed webhooks to subscribed endpoints. The system separates event acceptance and configuration from outbound HTTP execution.

## Components and ownership

| Component | Owns |
| --- | --- |
| Core | Workspace access, configuration, event acceptance, dispatch outbox, dashboard projections, reconciliation cursor |
| Delivery | Authoritative delivery state, attempt history, delivery inbox, retry and completion outbox |
| Contracts | Shared message validation, broker topology, Protobuf definitions, internal credentials and trace propagation helpers |
| UI | Dashboard workflows; communicates with Core |
| PostgreSQL | Durable business records, transactional outboxes, deduplication and checkpoints |
| RabbitMQ | Dispatch, completion, delayed retry and dead-letter transport |
| Redis | Distributed ingestion limits and endpoint rate, concurrency and circuit controls |

Both backend services are Java/Spring Boot applications. The UI is React/TypeScript. The Contracts JAR is a build dependency, not a separately deployed service.

## Delivery flow

See the [system diagram](diagrams/system.mmd) and [delivery sequence](diagrams/delivery-sequence.mmd).

1. Core authenticates and authorizes a submission and records sanitized request metadata.
2. It accepts an event under an application-scoped idempotency key. Event history, one projection per eligible destination and dispatch outbox rows commit together.
3. Outbox workers claim rows and publish persistent commands with broker confirmation.
4. Delivery consumes each command and uses its accepted configuration snapshot to call the destination.
5. Delivery commits attempt history, delivery state, its inbox marker, a cumulative status update and any outgoing retry command together.
6. A status notification carries every committed attempt and its retry/terminal state back to Core. Polling shows progress before finalization.
7. Core imports it into read projections and acknowledges the broker message after commit.

An event subscribed to two endpoints creates two independently processed deliveries. Both share the event ID and original trace, while delivery and message identities remain separate.

## Reconciliation

Core periodically queries Delivery's authenticated internal gRPC completion feed. Delivery orders latest status snapshots, including scheduled retries, by `(updated_at, id)`. Each snapshot includes complete attempt history. Core fetches without holding database resources, then locks and rechecks the cursor before applying a page and advancing its checkpoint in one short transaction. A stale page is discarded if another instance has advanced the cursor. This repairs projections when notification delivery or processing was interrupted.

## Scaling boundaries

Core and Delivery can run as multiple instances against their respective shared state. Outbox workers use database claims, delivery processing uses durable lease/token claims and short row locks, Redis coordinates endpoint controls, and reconciliation instances coordinate through a cursor-row lock.

Slow webhook calls are isolated from event-ingestion request threads. They still occupy Delivery listener capacity, but hold no database transaction or delivery row lock while waiting. Short claim/finalization transactions surround external I/O; listener concurrency remains bounded at four by default.

Core has separate one-thread schedulers for dispatch publication, reconciliation and outbox-age refresh. Delivery has separate one-thread schedulers for retry/completion publication and outbox-age refresh. Blocking broker confirmations do not consume the executor used by unrelated scheduled tasks. See [background task isolation](reliability.md#background-task-isolation).

## Telemetry

Host script launches retain rolling structured files alongside console output. Containers use console output with Docker-managed rotation. Both local modes export all three signals over OTLP to a Collector; hosted VPS defaults disable telemetry. Loki stores logs, Tempo stores traces, Prometheus scrapes Collector metrics, and Grafana provides their common UI. Custom business metrics cross the Micrometer-to-OTel bridge; automatic HTTP/runtime metrics belong to the agent. See [observability](observability.md).

## Guarantees and limits

Processing is at least once. A completed external HTTP side effect cannot be rolled back with PostgreSQL, and broker acceptance is not atomic with marking an outbox row published. Receivers must deduplicate repeated requests. See [reliability](reliability.md) and [design decisions](design-decisions.md).

See [Redis coordination](contracts/redis.md) for the key namespaces and coordination details.

## Lifecycle control

Core snapshots per-delivery deadlines and durably queues cancellation intent. Delivery owns success, dead/expired and cancelled decisions, with a dedicated cancellation consumer and a dedicated lifecycle recovery scheduler. Both control paths share delivery row locks, claim fencing, completion outbox and reconciliation with normal processing. Core never declares cancellation final before importing Delivery's completion. See [reliability](reliability.md#delivery-lifetime-and-cancellation).
