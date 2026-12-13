# Reliability and recovery

[Project overview](../README.md) · [Architecture](architecture.md)

## Acceptance and publication

Core requires an idempotency key for event acceptance. Equivalent application-scoped submissions return the original receipt; reusing a key for a different canonical request is rejected. The accepted event, destination projections and dispatch outbox commands commit together.

Each outbox poll claims available rows with `FOR UPDATE SKIP LOCKED`, a claim token and a 30-second lease. A worker publishes a persistent message, waits up to five seconds for confirmation after `send()` returns, checks unroutable returns, then marks the row published. The confirmation wait does not bound the entire send operation.

Failed publication releases the claim with a short backoff. Expired claims can be recovered after worker failure. Claim tokens fence database updates by stale owners but cannot prevent duplicate broker publication.

## Background task isolation

Each background responsibility has its own single-thread `ThreadPoolTaskScheduler`, selected explicitly by its `@Scheduled` annotation:

| Service | Task | Scheduler | Threads |
| --- | --- | --- | ---: |
| Core | Dispatch outbox publisher | `outboxScheduler` | 1 |
| Core | Completion reconciliation | `reconciliationScheduler` | 1 |
| Core | Outbox-age refresh | `metricsScheduler` | 1 |
| Delivery | Retry/completion outbox publisher | `outboxScheduler` | 1 |
| Delivery | Outbox-age refresh | `metricsScheduler` | 1 |

Broker confirmation waits no longer occupy the scheduler used by metrics or reconciliation. This isolates executor capacity, not shared database pools, CPU or broker resources. Publishing still claims and confirms one message at a time; a poll batch is not a batch of in-flight publications. Fixed delays and retry behavior are unchanged. More instances can claim different rows concurrently; asynchronous confirmations and additional publishing workers remain benchmark-driven changes. Thread names identify the service and task, and each scheduler retains the existing ten-second shutdown wait.

## Failure boundaries

| Boundary | Behavior |
| --- | --- |
| Domain transaction rolls back | Its outgoing outbox rows roll back with it |
| Broker accepts but outbox update fails | Publication may repeat; logical message identity remains stable |
| Consumer commit succeeds but ACK is lost | Redelivery is handled through inbox and persisted delivery state |
| Destination processes a request but response is lost | Webhook may repeat; recipient deduplication is required |
| Invalid message or permanent processing target | Reject without requeue to the configured dead-letter path |
| Transient processing failure | Confirm and route a replacement before acknowledging the original; requeue original on failed republish |
| Processing budget exhausted | Route to the configured DLQ |
| Endpoint control defers work | Retain the same webhook attempt without spending processing retry budget |

Publisher confirmation for a republish does not guarantee every later broker TTL/dead-letter transfer. The configured broker topology and operational durability must be considered separately.

## Attempts, progress and terminal outcomes

Delivery uses three phases:

1. **Claim:** a short transaction locks the delivery row, validates the accepted identity and inbox/attempt state, and commits a new UUID claim token with a database-clock expiry.
2. **Execute:** endpoint controls and the webhook run without a database transaction. The RabbitMQ consumer still waits for the bounded HTTP result; virtual-thread HTTP execution does not make the listener asynchronous.
3. **Finalize:** another short transaction locks the row and verifies the token and unexpired lease before committing the attempt, delivery state, inbox marker and status outbox and any retry command together. It clears its claim in the same commit. A stale worker cannot write an outcome or clear a successor's claim.

`DeliveryService.process` rejects an ambient transaction. Its two database phases use `TransactionTemplate` with a ten-second transaction timeout, applied to JDBC statements; this is not a socket-level or complete operation deadline. Database connections and row locks are released before endpoint controls or HTTP begin. The finalization advisory lock remains confined to the database phase.

An active claim or stale-worker finalization is deferred through the existing processing-delay route without incrementing the webhook attempt or processing-retry count. Pre-send endpoint deferrals release their own claim; uncertain failures retain it until expiry. Completed outcomes retain the existing ACK/dead-letter policy, after commit.

The claim lease defaults to 120 seconds (`DELIVERY_CLAIM_LEASE_MS`), with a 90-second minimum for the maximum 60-second HTTP timeout plus margin. It is not renewed. Recovery is triggered by RabbitMQ redelivery, not a database sweeper: a process/channel failure requeues unacknowledged work; an active claim causes delayed deferral until it expires. Failed replacement publication requeues the original. A retained row alone does not recover a message that is lost or removed from the broker.

If a process crashes after the destination accepts the request but before finalization commits, recovery can repeat the same webhook attempt. The delivery ID and receiver idempotency key stay stable. Lease fencing protects PostgreSQL state, not external HTTP: long process pauses or cancellation that does not stop network work can still overlap external sends. Exactly-once webhook execution is not guaranteed.

Webhook retries use a new command message ID and the same delivery ID. A terminal delivery is `SUCCEEDED`, `DEAD` or `CANCELLED`. Core imports cumulative attempt/status snapshots, deduplicates status message IDs and does not replace a terminal outcome with a conflicting notification.

## Database wait limits

Both services keep blocking JPA/JDBC and Hikari pooling. Application-created PostgreSQL sessions receive these defaults:

| Boundary | Default | Configuration |
| --- | ---: | --- |
| Pool capacity per service instance | 10 connections | `DB_POOL_MAX_SIZE` |
| Waiting for a pooled connection | 3000 ms | `DB_POOL_CONNECTION_TIMEOUT_MS` |
| Opening a PostgreSQL connection | 3 seconds | `DB_CONNECT_TIMEOUT_SECONDS` |
| Socket read inactivity | 15 seconds | `DB_SOCKET_TIMEOUT_SECONDS` |
| Waiting for each PostgreSQL lock | 2000 ms | `DB_LOCK_TIMEOUT_MS` |
| Individual SQL statement execution, including lock waits | 10000 ms | `DB_STATEMENT_TIMEOUT_MS` |
| Idle open database transaction | 15000 ms | `DB_IDLE_TRANSACTION_TIMEOUT_MS` |
| Spring default transaction timeout | 10 seconds | `spring.transaction.default-timeout` |

PostgreSQL limits are supplied through pgJDBC startup `options` on every new pooled connection. They apply to JPA, JDBC and application schema initialization, without changing the database server's global configuration. Connection validation is bounded at one second; the driver's cancellation connection uses two seconds. Restart services to apply changed session settings. URL-level driver parameters can override data-source properties; do not add competing timeout/options values to the JDBC URL.

Keep lock wait below statement timeout and socket read timeout above the statement/cancellation budget. These defaults suit the current small request/page sizes; tune them from measurements rather than increasing all limits together. Large migrations and maintenance need separately reviewed limits. PostgreSQL statement timeout bounds one statement, not a whole request. Spring transaction timeouts are enforced through participating persistence operations, not by forcibly interrupting application threads; idle-transaction timeout terminates abandoned idle sessions. No setting promises an exact end-to-end wall-clock deadline.

Timed-out transactions roll back; existing message-processing retry policy remains responsible for recovery. Automatic application retry is not added around arbitrary HTTP/API writes. Webhook execution and reconciliation fetching both reject ambient transactions and perform external I/O outside database transactions.

References: [Hikari configuration](https://github.com/brettwooldridge/HikariCP#configuration-knobs-baby), [pgJDBC connection parameters](https://jdbc.postgresql.org/documentation/use/), [PostgreSQL session timeouts](https://www.postgresql.org/docs/17/runtime-config-client.html).

## Reconciliation

Delivery assigns every committed attempt/control status timestamp under an advisory transaction lock held until commit, using a database-clock value strictly greater than the latest status timestamp. This prevents late commits from appearing behind the `(updated_at,id)` feed cursor. The lock is acquired after HTTP and is confined to the short database phase. This adds brief serialization per committed attempt; measure contention before replacing it with a different feed position scheme.

Core reads the current cursor in a short transaction, releases its resources, and fetches the authenticated gRPC page without a database transaction. A short apply transaction then obtains the cursor row using `FOR UPDATE SKIP LOCKED` and verifies that the cursor still equals the value used for the fetch. If another worker owns the row or has advanced it, the fetched page is discarded and the next scheduled pass reads the latest cursor. Multiple instances may perform the same read-only fetch; only a page based on the unchanged checkpoint can commit.

The winning transaction applies ordered attempt/status projections and advances the checkpoint together. Failed fetches change nothing; failed application rolls back both projections and checkpoint. The apply transaction has a ten-second timeout, and the gRPC call retains its separate default ten-second deadline. A busy or changed cursor ends the current pass rather than spinning.

## Replay and dead letters

UI replay creates a new delivery from retained history and currently eligible endpoint configuration. It retains the event and links to the failed or cancelled delivery. It does not consume or delete a broker DLQ message.

For broker dead letters, inspect identity and failure cause, resolve the underlying issue and check whether reconciliation or prior retries have already applied the outcome. Any operator republish must preserve logical identity, account for exhausted processing headers, and be confirmed before removing the original. Do not use queue purging as routine recovery.

## Coordination limits

Redis permits and half-open probes expire without renewal. Pauses longer than a lease or Redis state loss can weaken concurrency enforcement. Redis results and PostgreSQL commits are not atomic. PostgreSQL retains the authoritative business state.

## Verification

The default suites cover outbox tracing, acknowledgement paths, deduplication, claim deferral, transaction boundaries, attempt processing and projection behavior. CI also runs PostgreSQL-backed timeout and reconciliation tests (actual pool exhaustion, SQL cancellation, lock contention, stale fetches and atomic rollback), plus `DeliveryClaimDatabaseTest`: no row lock during slow HTTP, concurrent consumers, abandoned claims, stale-owner rejection, rollback after HTTP, and idempotent existing-schema upgrades. Opt-in tests exercise database ordering, Redis coordination, broker retry routing and gRPC. See [deployment](deployment.md) for the distinction between local verification and production operation.

See [Redis leases and failure semantics](contracts/redis.md) for the key namespaces and coordination details.

## Delivery lifetime and cancellation

Core captures an immutable `expiresAt` on each schema-v2 dispatch. `DELIVERY_MAX_AGE_SECONDS` defaults to 86400 (24 hours) and must be positive. The deadline starts at the delivery creation/acceptance timestamp, includes outbox delays, retries and deferrals, and survives automatic retries unchanged. Replay creates a new delivery with a fresh deadline and the current endpoint configuration. Legacy schema-v1 commands and existing rows use original command creation + 24 hours, not the time of upgrade.

Delivery persists `expires_at` and `cancel_requested`. An expired command is finalized as `DEAD` with `error=DELIVERY_EXPIRED` before acquiring a new HTTP claim. Expiration adds no attempt. A dedicated one-thread `lifecycleScheduler` polls every ten seconds (`DELIVERY_EXPIRATION_POLL_MS`), selecting expired or cancellation-requested nonterminal records without live claims. Each decision rechecks state under the row lock, uses the existing ordered finalization lock, and atomically persists the terminal result and completion outbox. Duplicate consumers and multiple recovery workers cannot produce another terminal transition or metric increment.

Core accepts authorized single/bulk cancellation and records the request with a deterministic, per-delivery cancellation outbox message. A separate durable cancellation queue has one consumer, so cancellation does not wait behind a large dispatch queue. The accepted snapshot lets cancellation arrive before dispatch; Delivery persists a `CANCELLED` record that later dispatch/retry messages cannot resurrect. Repeated requests are idempotent. Requests are asynchronous; HTTP 202 means intent was queued, not that cancellation won a race with an existing terminal result.

A live HTTP claim is not terminalized by the recovery worker. Cancellation records intent; the owning worker preserves its actual HTTP result and attempt history, then finalizes `CANCELLED` with `USER_CANCELLED`. It cannot undo a request already sent. An attempt claimed before expiration may finish successfully after its deadline; a failed attempt finishing after expiry becomes expired instead of scheduling another retry. A cancellation request observed before finalization takes precedence over the in-flight result. Already committed terminal states remain immutable. If a worker crashes, control finalization waits until the claim lease expires; stale writers are fenced. An unrecorded external HTTP side effect can still have occurred.

Status schemas v3/v4 support zero recorded attempts only for explicit expiration/cancellation reasons. The terminal `error` contains `DELIVERY_EXPIRED` or `USER_CANCELLED`; real attempt errors remain unchanged in `attempts[].error`, so these values can differ. No synthetic HTTP attempt is created. RabbitMQ and gRPC expose the same immutable status snapshot for each committed sequence; Core imports it through the existing inbox/projection path. Cancelled deliveries can be replayed, retain their history, and are counted separately from dead letters in the UI.

Recovery only covers records known to Delivery. If dispatch and cancellation both cannot reach Delivery during a broker outage, Core can remain pending beyond the deadline. Once dispatch arrives, an already-expired command is finalized without sending HTTP. This is not a strict end-to-end terminal-state SLA. Fixed retry delays, circuit-breaker behavior, rate/concurrency deferrals and processing retry budgets are otherwise unchanged. Exponential backoff, jitter and Retry-After remain deferred.

Cancellation requests and periodic recovery are separate executions from original ingestion. Their traces can therefore differ; event/delivery IDs retain durable linkage. This does not change the original happy-path span boundaries.

If infrastructure processing retries are exhausted before Delivery can persist its first record, the existing DLQ still requires operator recovery. A Delivery-only expiration sweep cannot infer work it has never received.

Verified locally on 2026-12-12: 192 default Java tests, 26 PostgreSQL/gRPC checks, 32 UI tests, UI production build, 12 deployment-script checks and the Docker lifecycle suite passed. Coverage includes fresh/existing schema upgrades, legacy deadline backfill, zero-attempt completion, cancellation before dispatch, cancellation during HTTP, expired claims, rollback, duplicate controls, preserved attempt history, replay lifetime and application authorization. The isolated Docker suite also verified terminal metrics and correlated Loki logs. Evidence: ignored `.local/security/reports/lifecycle-smoke.json`. Existing demo containers/data were left unchanged.

## Intermediate attempt projections

Every committed HTTP attempt emits one cumulative schema-v4 `delivery.status.updated` snapshot through the existing transactional outbox. Retry decisions include `RETRY_SCHEDULED`, latest result, `maxAttempts` and `nextAttemptAt`; terminal decisions clear the retry timestamp. Rate/concurrency/circuit deferrals and duplicate commands emit nothing. Core serializes application by delivery, deduplicates message IDs, and advances only newer sequences. Terminal outcomes remain immutable. Complete history in each snapshot repairs skipped or reordered attempt notifications. gRPC reads latest status snapshots to repair missed nonterminal updates as well as terminal ones.

The UI remains eventually consistent and polls every three seconds. Pending summaries include both untouched and retry-scheduled deliveries. A retry time is a scheduled target, not a guarantee: broker delay, backlog and endpoint controls may defer execution. Maximum attempts describe the accepted delivery snapshot, not mutable endpoint configuration. Existing records backfill their budget from the original dispatch outbox where available.

### Per-attempt status verification — 2026-12-13

Passed 239 Java tests with all PostgreSQL, Redis, RabbitMQ and gRPC suites enabled (zero failures/errors/skips), 53 UI tests, the UI production build, and 18 deployment/scanner unit tests. Existing-schema regressions remove/re-add the new columns and verify stable legacy identity, preserved history and idempotent initialization. Concurrent-commit tests verify that the status cursor cannot pass an uncommitted attempt. Projection tests cover missing/reordered snapshots, duplicates and immutable terminal outcomes.

The isolated OTel-off Docker suite verified two successful endpoints, visible attempts 1/3 and 2/3 before success and exhaustion, gRPC repair of a nonterminal snapshot while its status outbox remained unpublished, and duplicate handling after broker publication resumed. A real Chrome session on the upgraded local stack verified the detail panel progressing 1/3 → 2/3 → 3/3, history before finalization, retry time, cancellation availability and terminal cleanup, with no browser errors. The local stack was upgraded without resetting existing data; OTel remains off. Evidence: ignored `.local/security/reports/status-updates-verification.json`, `status-updates-smoke.json`, `status-browser.json`, and `retry-progress-browser.png`.

## Graceful shutdown

Both HTTP servers use Spring's graceful shutdown. Each Spring lifecycle phase has a 75-second budget. RabbitMQ listeners wait up to 70 seconds for in-flight handlers and do not force-stop normal processing; this allows the configured maximum 60-second webhook timeout plus a short finalization margin. Docker gives each backend 180 seconds overall because lifecycle phases may stop sequentially. These defaults are controlled by `SHUTDOWN_PHASE_TIMEOUT`, `RABBITMQ_SHUTDOWN_TIMEOUT_MS` and `JAVA_STOP_GRACE_PERIOD`. The listener setting is validated between 65 and 90 seconds; review all budgets together before changing them.

Dedicated scheduled workers retain their existing ten-second shutdown wait. Unfinished outbox claims recover through the existing lease mechanism. A graceful stop is a bounded drain, not an exactly-once guarantee: a kill, exhausted shutdown budget or crash after an external side effect can still require redelivery and recipient idempotency. Database resources remain released during the webhook call. Live status snapshots and completion outboxes resume after restart.

The reusable operational smoke test stops Delivery during a controlled twelve-second HTTP request and checks that its successful attempt commits before exit. It separately queues accepted work, disables ingestion and verifies that the existing work still completes. It does not prove loss-free behavior under every hard-kill timing.
