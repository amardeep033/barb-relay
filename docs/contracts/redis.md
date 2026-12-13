# Redis contract

[Contracts overview](../contracts.md) · [Project overview](../../README.md)

Redis coordinates admission and endpoint execution across service instances. PostgreSQL retains business history and deduplication; Redis contains transient coordination state.

## Keys and owners

| Key pattern | Owner | Type | Scope |
| --- | --- | --- | --- |
| `barb-relay:rate:registration:ip:<addressHash>` | Core | String | Fixed registration window shared by Core instances |
| `barb-relay:rate:ingestion:application:<applicationId>` | Core | Hash | One ingestion bucket shared by all keys and Core instances for an application |
| `barb-relay:rate:endpoint:<endpointId>` | Delivery | Hash | One endpoint bucket shared by Delivery instances |
| `barb-relay:concurrency:endpoint:<endpointId>` | Delivery | Sorted set | Active owned endpoint permits |
| `barb-relay:circuit:endpoint:<endpointId>` | Delivery | Hash | Endpoint circuit state and half-open probe ownership |

Prefixes, field names, script arguments and return values form a coordination contract across instances. They are implemented in the owning services rather than the shared Java Contracts module.

## Token buckets

Core and Delivery each load `redis/token_bucket.lua`. The scripts use Redis `TIME`, refill by elapsed milliseconds, clamp to capacity and consume one token atomically when available.

| Item | Contract |
| --- | --- |
| Hash fields | `tokens`, `last_refill_ms` |
| Arguments | Tokens per second, burst seconds, key TTL milliseconds |
| Capacity | Rate multiplied by burst seconds |
| Result | Integer `1` allowed; `0` denied |
| Expiration | Refreshed each invocation to the greater of configured TTL and burst duration |
| Missing key | Starts with a full bucket |

Core defaults to 100 requests/second per application, one burst second and a 120000 ms idle TTL. Authorized requests reaching ingestion include equivalent idempotent submissions. A denied token returns HTTP 429; Redis access failure or an invalid result returns HTTP 503.

Delivery takes requests/second from the accepted endpoint snapshot. Burst duration defaults to one second and idle TTL to 120000 ms. Denial defers the same attempt; Redis failure propagates to bounded processing-error retry handling.

## Endpoint concurrency

`semaphore_acquire.lua` accepts a unique permit UUID, concurrency limit and lease duration. It removes expired members, compares active cardinality with the limit, and inserts the owner's permit with lease-expiry milliseconds as its score. It returns `1` when acquired or `0` when full. Key expiry follows the latest active lease.

`semaphore_release.lua` removes only the supplied owner UUID. A stale worker cannot remove a different worker's replacement permit. Default lease duration is 120000 ms; accepted configuration is 70000–3600000 ms. Permits are not renewed.

A full semaphore defers rather than blocks the listener. Normal completion releases the permit. If HTTP cancellation may still be in progress or the request thread is interrupted, the permit remains until expiry. Release failures are logged without rolling back an already completed webhook.

## Endpoint circuit breaker

| Hash field | Meaning |
| --- | --- |
| `state` | `CLOSED`, `OPEN` or `HALF_OPEN` |
| `failures` | Consecutive recorded endpoint failures in the current state/generation |
| `generation` | Fences results from earlier circuit generations |
| `open_until` | Redis-clock milliseconds until another probe may start |
| `probe_owner`, `probe_until` | Owned half-open probe and lease expiry |

The acquire script receives a candidate owner UUID, probe lease and state TTL. It returns `C:<generation>` for a closed permit, `H:<generation>:<owner>` for a half-open probe, or an empty string when blocked. Missing state starts closed.

The result script checks state, generation and probe ownership before applying success/failure. It returns `1` for an applied result or `0` for a stale permit. A late result from an older closed generation cannot close a newer open circuit. The abandon script releases only the matching unused half-open probe and makes it eligible for a replacement immediately.

Defaults are five consecutive failures, 30000 ms open duration, 120000 ms probe lease and 3600000 ms state TTL. State TTL must be at least open duration plus probe lease. Leases are not renewed and key expiration resets circuit history.

Failure includes HTTP 5xx, 408, 425, 429 and the classified network, resolution, timeout and response-read failures. Other completed HTTP responses count as circuit success even if they are permanent business failures. Local destination-policy and signing failures are neutral. Result-recording failures are logged without rolling back the webhook result.

## Execution order and retries

Delivery acquires the concurrency permit, then circuit permission, then a rate token before sending. This avoids spending rate tokens while a circuit is open. If another control prevents sending, the owned permits are released when safe.

Rate exhaustion, unavailable concurrency or an open circuit defers the same command through the processing retry queue without spending a webhook attempt or incrementing the processing-error count. Redis acquisition failures use bounded processing-error retries. See [RabbitMQ retry semantics](rabbitmq.md#retry-contract).

## Atomicity and failure limits

Each Lua invocation atomically updates its own Redis key using server time. Acquiring multiple controls is not one atomic transaction, and Redis updates are not atomic with PostgreSQL commits or external HTTP. Consumed rate tokens are not refunded after later failures.

Redis state loss resets buckets, permits and circuit history. Workers or network tasks outliving a permit lease can overlap replacement work. Commands for an endpoint can carry different accepted rate/concurrency snapshots, so these controls are not an absolute limit under configuration changes, long pauses or state loss.

All instances coordinating the same application/endpoint must share the same Redis namespace and compatible key/script semantics. Key-layout or script changes require deployment compatibility review.

## Implementation and configuration

- [Core ingestion limiter](../../barb-relay-core/src/main/java/com/barbrelay/core/event/IngestionRateLimiter.java)
- [Delivery endpoint controls](../../barb-relay-delivery/src/main/java/com/barbrelay/delivery/endpoint/)
- [Core Lua script](../../barb-relay-core/src/main/resources/redis/token_bucket.lua)
- [Delivery Lua scripts](../../barb-relay-delivery/src/main/resources/redis/)
- [Deployment connection settings](../deployment.md#configuration)

Connection settings are `REDIS_HOST`, `REDIS_PORT`, optional `REDIS_PASSWORD`, `REDIS_CONNECT_TIMEOUT` and `REDIS_COMMAND_TIMEOUT`. Defaults and control-specific validation are defined in each service's application properties and Java constructors.

## Registration fixed window

Core owns `barb-relay:rate:registration:ip:<sha256(client-address)>`. The Lua script atomically creates a counter with an expiring window, increments allowed submissions and returns remaining TTL when exhausted. Defaults are five submissions per 900 seconds. Rejected calls do not extend the window. The address hash avoids storing the raw address in this key; it is not encryption or anonymization.

All Core replicas share the same Redis budget. A new address gets its own window. A Redis error or invalid script result fails registration closed with HTTP 503; it does not affect existing users' session reads. This fixed window is separate from ingestion/endpoint token buckets and does not change their behavior. Keys expire automatically; no manual retention job is required.
