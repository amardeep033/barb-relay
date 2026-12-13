# Benchmarks

These measurements predate per-attempt status publication (added 2026-12-13). That change adds status outbox records, broker traffic and projection writes for retries; rerun the benchmarks before treating the recorded throughput as current capacity.

[Project overview](../README.md) · [Measured data](benchmark-results.json) · [Reusable runner](../scripts/benchmark.py)

Measured locally on **12 December 2026**. These are bounded, single-host experiments with VPS-style container limits, not production capacity guarantees or latency SLOs. The existing demo stack and its data were preserved.

## Results at a glance

| Workload | Accepted events/s, median run | Completed deliveries/s, median run | Completion p50 / p95 / p99 (seconds) |
| --- | ---: | ---: | --- |
| Ingestion, no subscribers | 58.60 | Not applicable | Not applicable |
| Fast receiver, one Delivery | 44.43 | 27.38 | 2.89 / 5.18 / 5.46 |
| 250 ms receiver, one Delivery | 48.23 | 13.73 | 5.98 / 10.45 / 10.90 |
| 250 ms receiver, two Delivery instances | 47.71 | 23.03 | 3.03 / 4.39 / 4.63 |

The fast-receiver repetitions still varied substantially despite extended warm-up (see the per-run rates below). Treat their median as a descriptive result, not an established steady-state ceiling.

The two-instance slow-receiver run achieved **1.68×** the median completed-delivery rate of one instance, with twice the Delivery CPU/memory budget. Recovery and burst results are reported separately below.

## Environment and revision

| Setting | Actual configuration |
| --- | --- |
| Host | Intel Core i7-1370P, 14 physical cores / 20 logical CPUs, approximately 31 GiB RAM |
| OS | Ubuntu 24.04.5 LTS, x86-64; host-backed NVMe filesystem |
| Docker / Compose | Docker 29.1.3; Docker Compose version 2.40.3+ds1-0ubuntu1~24.04.1 |
| Java | Temurin 21.0.13.1+2, Spring Boot 4.0.10 |
| Data services | PostgreSQL 17.12, RabbitMQ 4.3.6, Redis 7.4.12 |
| Core | 1 container, 1 CPU, 768 MiB memory; Tomcat maximum 32 threads |
| Delivery | 1 or 2 containers, each 1 CPU / 768 MiB; four RabbitMQ consumers and prefetch 1 per instance |
| PostgreSQL / RabbitMQ | Each 1 CPU / 512 MiB; RabbitMQ Erlang schedulers `+S 2:2` |
| Redis | 0.5 CPU / 128 MiB |
| Nginx / UI | Each 0.25 CPU / 64 MiB; requests enter through Nginx HTTPS |
| Controlled receiver | One Python receiver per Delivery network namespace, each 0.5 CPU / 128 MiB |
| JVM | `-XX:MaxRAMPercentage=65`; Java agent disabled, all OTLP exporters `none` |
| Database pools | Maximum 10 connections per Java instance; configured connection/SQL/lock timeouts unchanged |
| Outboxes | Batch size 20, fixed delay 250 ms, sequential publishing and five-second confirmation timeout |
| Retry/recovery | 30-second processing-retry delay, 120-second delivery claim lease, normal restart policy |
| Git commit | **Unavailable: repository has no first commit.** No commit or index changes were made by the benchmark. |

Image IDs and the source-manifest SHA-256 are included in [the measured data](benchmark-results.json). The source fingerprint was captured at the beginning of the run; the local evidence includes the per-file manifest. Image IDs identify the actual binaries, while a future rebuild of mutable base tags can differ.

This was a shared development laptop, not an isolated performance host. The existing demo/observability containers remained running. The host had approximately 18 GiB available RAM and already had swap in use before testing. CPU quotas were used without CPU pinning on this heterogeneous laptop. Scheduling, JIT compilation, filesystem caching and background activity can affect these results.

## Methodology

- The runner creates a unique Compose project with fresh volumes, random credentials and trusted local TLS certificates. It never reads the deployment `.env` or touches existing volumes. Monitoring containers are omitted.
- Authentication, CSRF for setup, HTTPS certificate verification, webhook signing and application validation remain enabled. The disposable fixture alone enables the existing literal-loopback receiver policy; production configuration is unchanged.
- Each scenario uses a unique event type/endpoint URL and unique idempotency keys. Delivery scenarios have **one endpoint per event**. The zero-subscriber ingestion comparison intentionally excludes delivery/outbox work.
- Requests contain 256 bytes of padding plus small JSON metadata. Exact request sizes are retained in `requests.json`; webhook body sizes are recorded in the receiver ledger. These are small payload tests, not payload-size sensitivity tests.
- The load generator uses Python's standard library, 16 concurrent clients normally and 32 for the burst. Each HTTP request opens a fresh TLS connection. These are finite, closed-loop batches, not a constant arrival-rate or sustained saturation test.
- Warm-up is excluded: 2,000 ingestion-only events, then 300 fast deliveries; another 300 slow deliveries after scaling to two workers, and 20 before the burst. Calibration with only 30 warm-up events showed a pronounced throughput ramp and was discarded.
- Each ingestion/fast/slow/scaling condition has three measured repetitions. Ingestion-only uses 600 events per repetition; each delivery repetition uses 200. Burst and crash recovery are single controlled runs.
- Acceptance throughput is accepted responses divided by submission wall time. HTTP latency uses a monotonic clock and includes TLS, application work and response reading. Throughput is the median of per-run rates; reported latency percentiles pool requests/deliveries across that condition, using nearest rank.
- Completion throughput is terminal deliveries observed in Core divided by the full window from first submission until all expected deliveries are observed terminal. Completion latency runs from each client request's start to the first SQL poll observing its committed Core terminal projection. Polls wait 250 ms between queries, plus SQL/Docker execution overhead. These are observation-latency upper estimates, not exact commit timestamps. Core's `updated_at` is deliberately not used because it carries Delivery's completion time.
- Database/backlog and RabbitMQ management samples are taken approximately every second. Broker management statistics have their own refresh lag, so queue peaks are **sampled lower bounds**. Different queue/outbox peaks need not occur at the same instant and must not be added together. Docker CPU/memory samples arrive roughly every five seconds; collection itself adds overhead. Short submission windows can fall between CPU samples, and phase boundaries are approximate; a sampled zero does not mean a service did no work.
- Ingestion and endpoint rates are set to 100,000/s for this isolated test; endpoint concurrency is 1,000, timeout 10 seconds, maximum attempts three. No rate/concurrency deferral is expected at these loads. Actual HTTP response counts, terminal states and receiver identities are checked before accepting a result.

## 1. Event ingestion

| Path | Requests across three runs | Events/s in runs 1 / 2 / 3 | HTTP p50 / p95 / p99 (ms), pooled |
| --- | ---: | --- | --- |
| No subscribers | 1800 | 50.52 / 58.60 / 60.07 | 281.87 / 499.37 / 694.54 |
| One fast subscriber | 600 | 41.81 / 44.43 / 55.65 | 313.88 / 503.78 / 590.39 |

All measured submissions received HTTP 202. There were no 429 responses or request timeouts. The zero-subscriber number is not the capacity of the complete delivery pipeline: creating projections/outbox rows and processing completions adds work to Core.

Core CPU pressure and the extra writes for subscriber fan-out are candidate constraints; these short runs do not identify an expensive method or prove a unique bottleneck. Preserve durable acceptance/idempotency. Potential follow-up: profile CPU and SQL under a sustained run, then compare connection reuse and carefully batched database work before changing concurrency.

## 2. End-to-end delivery with a fast receiver

Three batches of 200 deliveries used a receiver with no intentional delay. Completed-delivery rates were **20.03 / 27.38 / 32.28 deliveries/s**; pooled completion p50/p95/p99 were **2.89 / 5.18 / 5.46 seconds**. All 600 deliveries succeeded on one persisted attempt, with no receiver duplicates.

The sampled peak pending count was 121; Core's unpublished outbox reached 118 rows. A fast receiver does not remove ingestion, publication, database and completion-processing costs. Outbox accumulation demonstrates that asynchronous work can lag acceptance; it does not by itself prove publisher confirmations are the sole bottleneck.

Trade-off: durable outboxes and confirmed publishing add database/broker round trips in exchange for recoverability. Potential follow-up: measure per-stage service times before evaluating larger claim batches, pipelined confirmations or transaction batching. No such optimization was applied here.

## 3. Fast versus slow receiver

With a controlled **250 ms response delay**, one Delivery instance completed **13.74 / 13.53 / 13.73 deliveries/s**. Pooled completion p50/p95/p99 were **5.98 / 10.45 / 10.90 seconds**. All 600 deliveries succeeded without duplicate receiver requests.

Four occupied consumers imply an ideal ceiling of 4 / 0.25 = **16 attempts/s** before database, network and bookkeeping costs. The measured median was 13.73 deliveries/s. Slow receiver time consumes consumer capacity even though the HTTP operation runs on a virtual thread. Core can continue accepting work, so this cost appears as backlog and longer delivery latency.

Trade-off: bounded blocking consumers are straightforward to reason about but reduce capacity for slow destinations. Potential follow-up: benchmark additional workers and destination-level fairness first; an asynchronous listener requires separate acknowledgement, lease and backpressure design. Do not replace blocking execution merely to make it asynchronous.

## 4. One versus two Delivery instances

Both conditions used 250 ms receivers, 200 events per repetition, the same shared endpoint limits and the same Core/PostgreSQL/RabbitMQ/Redis instances.

| Delivery instances | Total consumer slots | Completed deliveries/s in runs 1 / 2 / 3 | Median |
| --- | ---: | --- | ---: |
| One | 4 | 13.74 / 13.53 / 13.73 | 13.73 |
| Two | 8 | 24.40 / 23.03 / 22.25 | 23.03 |

Observed speedup: **1.68×**. The second worker adds a CPU, 768 MiB memory allowance and another ten-connection pool; this is not a same-resource efficiency comparison. All 600 two-instance deliveries succeeded once at the receiver. Scaling retained shared claims, deduplication and endpoint gates.

Trade-off: Delivery replicas add processing slots and completion publishers, but Core and the data services remain shared. Potential follow-up: increase workers gradually while watching Core CPU, broker backlog and the total database connection budget; do not extrapolate this result linearly to arbitrary replica counts.

## 5. Burst and backlog drain

One Delivery instance, a 250 ms receiver and 32 submitting clients:

| Measurement | Actual result |
| --- | ---: |
| Accepted / succeeded | 300 / 300 |
| Submission window | 4.39 s |
| Accepted rate over submission window | 68.36 events/s |
| Sampled peak Core pending deliveries | 242 |
| Sampled peak unpublished Core / Delivery outbox | 115 / 4 |
| Sampled peak delivery-main ready / unacknowledged | 194 / 4 |
| Drain after last accepted response | 17.10 s |
| Complete window, including submission | 21.60 s |
| Completion p50 / p95 / p99 | 9.12 / 16.89 / 17.53 s |

This was a bounded concurrent burst, not 300 simultaneous arrivals. No accepted delivery was discarded or duplicated at the receiver. The drain measurement waits for **Core terminal projections**, not merely an empty broker queue; work can also reside in outboxes and active handlers.

Trade-off: queueing absorbs a finite burst while increasing completion latency; it does not provide unlimited capacity. Potential follow-up: bound admission by operational backlog/tenant quotas and choose a delivery SLO after longer runs. Existing rate limiting is not a substitute for measuring drain capacity.

## 6. Worker crash and restart

Twelve events targeted a receiver that records an external side effect before waiting three seconds to respond. After at least one request arrived, the runner sent **SIGKILL** to the only Delivery process. PostgreSQL, RabbitMQ and the independent receiver remained running. After a four-second pause and a database observation it explicitly started Delivery and restored the receiver in the worker's network namespace.

| Measurement | Actual result |
| --- | ---: |
| Accepted / succeeded in Core | 12 / 12 |
| Receiver accepts observed immediately before kill | 4 |
| Persisted attempts observed after kill, before explicit start | 0 |
| Total receiver requests / distinct delivery IDs | 16 / 12 |
| Repeated receiver requests | 4 |
| Final persisted attempts | 12 |
| SIGKILL to all Core projections terminal | 123.78 s |
| Lost accepted deliveries within the recovery window | 0 |

The snapshot before kill is not an atomic count of every request already in flight. The receiver ledger is authoritative for the observed external requests. A process can die after the receiver accepts a webhook and before the result commits, so database attempt history can undercount externally observed requests. Stable delivery identities let a real receiver deduplicate these repeated effects.

The 120-second claim lease protects ownership after crashes; broker redelivery/processing retry can wait for that lease, so restart alone does not guarantee immediate completion. A shorter lease speeds recovery but risks overlapping a legitimate slow attempt. Potential follow-up: tune leases only against the maximum request deadline and measured restart behavior. This test supports at-least-once delivery; it does not establish exactly-once external effects or test host/database/broker failure.

## Resource observations

CPU is Docker's percentage of one logical CPU; approximately 100% corresponds to the Java services' one-CPU quota. Short samples can slightly exceed it. Memory is Docker working-set usage, not JVM heap size. Values below cover the named measured conditions and exclude warm-up; the two Delivery values are per replica.

| Scenario | Core CPU mean / peak (%) | Delivery CPU mean / peak (%) | Peak Core / Delivery memory (MiB) | Peak DB connections |
| --- | --- | --- | --- | ---: |
| Ingestion only | 90.5 / 105.7 | 12.2 / 60.0 | 480.1 / 300.4 | 20 |
| Fast receiver | 57.8 / 77.6 | 67.3 / 98.6 | 480.9 / 301.8 | 20 |
| 250 ms, one worker | 26.5 / 98.5 | 36.5 / 87.4 | 480.2 / 308.9 | 21 |
| 250 ms, two workers | 40.2 / 104.2 | 22.0 / 35.9; 49.7 / 74.1 | 482.3 / 306.5 + 284.5 | 31 |
| Burst | 18.2 / 55.5 | 24.3 / 35.5 | 482.3 / 307.6 | 21 |
| Crash/recovery | 1.2 / 8.5 | 31.5 / 108.2 | 483.7 / 289.8 | 21 |

The crash/recovery resource row includes process startup and idle lease waiting, so its average CPU is not comparable to a saturated worker.

The database connection count excludes the sampling query itself but includes the independent completion observer when it overlaps; application pool maxima are 20 connections for one Delivery instance and 30 for two. Short-lived `idle in transaction` states are sampled separately in the JSON evidence; they are not proof of a transaction held across HTTP.

The maximum sampled number of other transactions older than one second was **0**. Sampling can miss short activity and does not replace transaction-boundary correctness tests.

One Docker stats probe failed while a replica was being removed in the excluded `scale-transition` phase; this is retained in the evidence. No workload completion-observer or database/queue sampling errors occurred.

Detailed PostgreSQL, broker, Redis, Nginx and per-replica CPU/memory samples are summarized in [benchmark-results.json](benchmark-results.json). Queue peaks and outbox counts identify where work accumulated; no CPU profiler or lock-wait analysis was performed, so causal bottleneck claims remain limited.

## Reproduce

From the repository root, with Docker/Compose, Python 3 and OpenSSL installed:

```bash
# Optional: build dedicated benchmark images from this checkout.
# This template supplies build-time Compose variables; no deployment secrets are read.
IMAGE_TAG=benchmark docker compose --env-file infra/local.env.example \
  -f infra/compose.yml build core delivery ui

python3 scripts/benchmark.py --tag benchmark --repetitions 3
```

The published run used the already-built `local` images whose IDs are recorded in the results JSON. To test those same installed images, use `--tag local`. Performance runs are manual and are not added to CI's pass/fail thresholds.

Each invocation writes `.local/benchmarks/<UTC timestamp>/` with `metadata.json`, `source-manifest.json`, `results.json`, `requests.json`, `completions.json`, `samples.json`, `receiver.jsonl`, monitoring errors and an operations log. Local evidence is gitignored; the shareable results JSON contains non-secret aggregates. The six scenarios use bounded request counts, 30-second HTTP timeouts, 100-second normal drain deadlines and a 240-second crash-recovery deadline. Startup/scaling commands also have timeouts. Cleanup removes only that invocation's receiver containers and Compose project/volumes, including on normal exceptions or Ctrl+C; an uncatchable kill of the benchmark harness itself can require manual cleanup of its named project.

## Limits and next measurements

These results do not cover sustained saturation, large payloads, large historical tables, fairness across tenants, public network latency, telemetry overhead, production disks, database/broker outages or an entire host crash. Closed-loop traffic can under-represent an overloaded system's latency. The finite repetitions and shared laptop do not establish statistical confidence intervals.

The next useful experiment is a longer constant-arrival-rate test on an otherwise idle deployment-sized host, with CPU profiling and per-stage timings. Compare telemetry on/off separately. Re-run after the first Git commit and publish that commit's hash alongside fresh image IDs. Potential optimizations above are hypotheses for later testing, not changes made by this benchmark.
