# Design decisions

[Project overview](../README.md) · [Architecture](architecture.md)

These decisions describe the implemented system and its trade-offs.

| Decision | Reason | Consequence |
| --- | --- | --- |
| Separate Core and Delivery | Isolate configuration and acceptance from slow destination HTTP calls | Two services, two durable state boundaries and asynchronous dashboard updates |
| Share a Contracts module | Keep dispatch, completion, broker and Protobuf definitions consistent | Changes must be reviewed for compatibility; both services depend on the shared JAR |
| Transactional outboxes | Commit outgoing instructions alongside business state | Polling and duplicate publication are possible; consumers need deduplication |
| Inbox and delivery-state checks | Handle broker redelivery and overlapping completion paths | Deduplicates committed processing but cannot make external HTTP exactly once |
| Immutable dispatch snapshots | Preserve the destination, credential and policy accepted with the event | Configuration edits do not rewrite queued work; historical snapshots coexist |
| Short claim/finalization transactions | Release database resources during external HTTP; tokens fence stale database writers | Leases and redelivery recover unfinished work; a crash after HTTP can repeat the request, so recipients still need deduplication |
| Delivery owns retry policy | Keep attempt history and retry decisions in one service | Core's projection can remain pending until final completion |
| Separate processing retries and webhook retries | Distinguish infrastructure failures from recorded webhook attempts | Independent budgets, queues and failure handling |
| Redis for distributed endpoint controls | Coordinate limits and circuit state across workers | Redis availability, lease expiry and state loss affect enforcement |
| Final-only gRPC reconciliation | Repair projections without querying Delivery's database directly | Fetch outside transactions; lock and compare the original cursor during atomic apply, discarding stale pages |
| Bounded database waits | Fail contended or stuck work instead of retaining resources indefinitely | Per-session PostgreSQL limits, pool/driver timeouts and short transactions require workload-based tuning |
| SQL for queue/projection work, JPA for configuration | Express claims, conflicts and bulk updates directly while retaining entity-oriented configuration workflows | Two persistence styles with explicit transaction ownership |
| Java agent plus explicit outbox propagation | Instrument supported libraries while bridging durable asynchronous boundaries | Pin and verify instrumentation behavior; persist W3C context |
| Unified OTLP pipeline | Route all optional telemetry through the Collector while keeping vendor configuration outside domain code | Five local monitoring containers; Docker owns container log retention; optional direct JVM tests can enable rolling files independently of export |
| Micrometer business metrics with agent bridge | Preserve existing business instruments while using one OTLP metrics export path | Filter overlapping Spring HTTP/runtime meters and verify bridge histogram units |
| SQL-backed business history | Retain authoritative user-visible counts, requests and attempts | Telemetry supplements history and is not business accounting |

## Deferred choices

Application images and a single-VPS Nginx/Compose deployment template are provided. Host provisioning, public certificate issuance/renewal, managed infrastructure, durable trace retention, alerting and load-test targets remain deployment decisions. See [deployment](deployment.md), [benchmarks](benchmarks.md) and [observability](observability.md).
