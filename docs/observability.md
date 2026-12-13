# Observability

[Project overview](../README.md) · [Deployment](deployment.md)

## Signal flow

```mermaid
flowchart TD
    App[BarbRelay Core and Delivery] -->|Console| Logs[Docker-managed rotating logs]
    App -->|Independent OTLP exporters| Collector[OpenTelemetry Collector]
    Collector -->|Logs over OTLP HTTP| Loki[Loki]
    Collector -->|Traces over OTLP HTTP| Tempo[Tempo]
    Collector -->|Prometheus scrape endpoint| Prometheus[Prometheus]
    Loki --> Grafana[Grafana]
    Tempo --> Grafana
    Prometheus --> Grafana
```

Applications use only the OpenTelemetry export interface. They do not send directly to Loki, Tempo or Prometheus. Collector configuration owns routing. Jaeger and direct application Prometheus scraping have been removed.

## Instrumentation and metric ownership

The pinned Java agent instruments supported HTTP, JDBC, RabbitMQ, runtime and Logback operations. OpenTelemetry API spans and annotations retain the business/outbox tracing boundaries.

| Measurement | Owner and path |
| --- | --- |
| HTTP and runtime/JVM metrics | Automatic Java-agent instrumentation → OTel SDK |
| `barb_relay.*` business instruments | Micrometer → agent Micrometer bridge → OTel SDK |
| Operational logs | Logback → console and agent OTLP log bridge |
| Distributed traces | Agent/API → OTel SDK |

Both `OTEL_INSTRUMENTATION_MICROMETER_ENABLED` and `OTEL_INSTRUMENTATION_SPRING_BOOT_ACTUATOR_AUTOCONFIGURE_ENABLED` are enabled. Existing custom timer/gauge code remains Micrometer-based. Spring's overlapping HTTP and runtime meters are filtered out; its Prometheus registry is removed. Management exposes health only.

The SDK exports metrics to the Collector with OTLP. Prometheus scrapes the Collector on port 9464; it does not scrape the applications. The Collector exports OpenMetrics for histogram/exemplar support. Backend signal export remains separate from business transaction success.

## Execution modes

| Setting | Hosted VPS | Local Docker |
| --- | --- | --- |
| Application runtime | Docker | Docker |
| Agent and OTLP export | Off | On |
| Console output | Yes | Yes |
| Application rolling files | No | No |
| Console retention | Docker rotation | Docker rotation |
| Collector, Loki, Tempo, Prometheus, Grafana | Not started | Compose |

Logging destinations, exporters and infrastructure startup remain independent. Applications export OTLP only; Collector configuration routes the signals. Official images run the monitoring backends.

### Hosted VPS

Use `infra/.env.example` as the deployment template. Defaults are `OTEL_JAVAAGENT_ENABLED=false`, all three exporters `none`, and an empty `COMPOSE_PROFILES`. No monitoring containers start. Applications emit console logs only. The base Compose configuration bounds Docker's `json-file` logs to three files of 10 MB per container; production overrides add resource limits and restart policies.

Do not apply the local environment template on the VPS. To enable telemetry there later, explicitly enable the agent, desired exporters and observability profile; no application code change is needed.

### Local Docker

Initialize credentials and certificates as described in [deployment](deployment.md), then use the complete local environment file by itself:

```bash
cp -n infra/local.env.example infra/.env.local
# Set the database, RabbitMQ and Redis passwords in infra/.env.local.

docker compose --env-file infra/.env.local \
  -f infra/compose.yml up -d --build --wait
```

The local environment file contains all required configuration and enables the agent, all three OTLP exporters, 100% local trace sampling and the `observability` profile. Change individual exporters to `none` in `infra/.env.local` if needed. Docker applications remain console-only, with rotation in the base Compose file even when `compose.prod.yml` is omitted. Use the same single environment file for subsequent `logs`, `ps`, `stop` and `down` commands. Shell environment variables take precedence over environment files.

### Isolated verification

Use `python3 scripts/container_smoke.py --tag YOUR_IMAGE_TAG --observability` for Docker-based signal verification, or `--lifecycle` for expiration and cancellation scenarios. These checks use disposable stacks and preserve the local demo.

The optional host-based browser-test harness remains a development test utility. Its `--otel` option requires an existing pinned Java agent at `OTEL_AGENT_PATH` (default `.local/otel/opentelemetry-javaagent-2.33.1.jar`) and a running Collector. It does not download the agent or start monitoring infrastructure.

## Logging and retention

Docker is the supported runtime workflow and uses console logging. The optional `local-files` Spring profile remains available for direct JVM development and the isolated browser-test harness; it writes ECS JSON to `.local/logs/barb-relay-core.json` and `barb-relay-delivery.json`.

`BARB_RELAY_LOG_DIR` overrides the direct-JVM log directory. Logback rolls at 10 MB or a date change, retains seven days and caps archives at 100 MB per service. Tune with `LOG_MAX_FILE_SIZE`, `LOG_MAX_HISTORY` and `LOG_TOTAL_SIZE_CAP`. The active file adds approximately one rollover-size beyond the archive cap. These properties apply only when the file profile is active.

Containers have no application log volumes and do not activate `local-files`. Inspect retained console output with `docker compose logs`. The Docker log driver owns its files; applications do not manage or rotate them. Previously created `core_logs`/`delivery_logs` volumes are no longer mounted; retain or remove those specific old volumes deliberately, without deleting database volumes.

With an active instrumented operation, trace/span IDs correlate console/file and centralized logs. IDs can be absent without active context. OTLP logs come from the Logback bridge rather than file tailing, so file retention and Loki retention remain independent. Changing exporter environment variables requires restarting host applications or recreating containers. Exporters `none` disable export; disabling the agent separately removes its instrumentation.

## Grafana and backend storage

Grafana is provisioned with Prometheus, Tempo and Loki data sources and a small BarbRelay dashboard. Tempo links to correlated Loki logs; Loki trace metadata links back to Tempo; Prometheus exemplars can link to Tempo when emitted by the instruments.

Grafana (3000), Prometheus (9090) and the Collector OTLP HTTP receiver (4318) publish only to host loopback. Loki, Tempo and the Collector's metrics endpoint remain on the private Docker network. Use an SSH tunnel for remote Grafana access; authentication is enabled and public signup is disabled.

Deployment initialization generates `infra/secrets/grafana-admin.key`, mounted only into Grafana. `GRAFANA_ADMIN_USER` defaults to `admin`. Grafana stores account state in its volume; changing the initial password file does not rotate an existing account automatically.

Loki uses filesystem TSDB storage with 72-hour retention. Tempo uses the monolithic 2.10 release line with local WAL/blocks and 72-hour retention. Prometheus retains seven days. All stores and Grafana state use named volumes. These are single-node settings, not replicated durable storage; volume backups and disk monitoring remain operational responsibilities.

## Correlation and cardinality

W3C `traceparent` and `tracestate` remain persisted on both outboxes. Each worker extracts from root context and creates a new span for its row. Message/event/delivery IDs retain their business meaning independently of telemetry sampling and retention.

Custom gauges describe oldest unpublished dispatch/completion age. The webhook business timer includes policy, signing and HTTP completion and uses bounded outcome/status-class labels. Gauge refresh failure reports `NaN`; an empty backlog reports zero. Verified Collector names include `barb_relay_dispatch_outbox_oldest_unpublished_age_seconds`, `barb_relay_completion_outbox_oldest_unpublished_age_seconds`, `barb_relay_webhook_attempt_duration_seconds_{bucket,sum,count}` and automatic `http_server_request_duration_seconds_{bucket,sum,count}`. The dashboard uses these seconds-based measurements.

Keep request, event, delivery, application and endpoint IDs out of metric labels. Resource-level service/instance identity distinguishes processes. IDs belong on relevant spans/logs; secrets and customer bodies must not be added to telemetry.

## Configuration sources and limits

- [Collector pipelines](../infra/observability/collector.yml)
- [Loki configuration](../infra/observability/loki.yml)
- [Tempo configuration](../infra/observability/tempo.yml)
- [Prometheus scrape](../infra/observability/prometheus.yml)
- [Grafana provisioning](../infra/observability/grafana/provisioning/)

Application and Collector batches/queues are memory-backed and bounded. Outages and hard kills can lose exported telemetry; script-mode disk logs continue as long as their filesystem is writable; container console retention is controlled by Docker. This is not guaranteed eventual delivery of all logs or spans. Filesystem permission failures, full disks, retention, sampling and very long retry traces require explicit operational handling. SQL business records remain authoritative.

The pinned backend configuration uses native Loki OTLP ingestion and explicitly bound Tempo receivers. See [Loki OTLP ingestion](https://grafana.com/docs/loki/latest/send-data/otel/) and [Tempo receiver configuration](https://grafana.com/docs/tempo/latest/configuration/).

Configuration behavior follows [Spring Boot logging](https://docs.spring.io/spring-boot/reference/features/logging.html) and [Compose environment file precedence](https://docs.docker.com/compose/how-tos/environment-variables/variable-interpolation/).

## Final lifecycle scope

Tracing boundaries remain unchanged. Application lifecycle logs are structured SLF4J events:

| Event | Boundary |
| --- | --- |
| `event.accepted` | Newly accepted event, after commit; event/application/request IDs and deliveries created |
| `webhook.attempt.completed` | Every completed business attempt, including failures; IDs, attempt number, outcome, HTTP status and elapsed milliseconds |
| `delivery.completed` | First terminal projection transition in Core, after commit; includes broker completion and reconciliation |

Compose and the optional browser-test harness enable the pinned agent's `OTEL_INSTRUMENTATION_COMMON_LOGGING_STRUCTURED_ATTRIBUTES_INCLUDED` selector (`*`) so SLF4J fields reach Loki as structured metadata. Console output renders key/value fields; local ECS files retain them as JSON. See [OTel Logback key/value capture](https://opentelemetry.io/blog/2024/collecting-otel-compliant-java-logs-from-files/).

Retries generate separate attempt logs. Duplicate ingestion and already-applied terminal snapshots do not emit committed-success logs again. Webhook completion describes the external attempt, not proof that its result was persisted. A crash after HTTP and before commit can repeat that external attempt. Commit callbacks restore the originating OTel context without creating new spans; the referenced span may already have ended.

The Micrometer counter `barb_relay.delivery.finalized` exports as `barb_relay_delivery_finalized_total`, with only `outcome=success|dead|cancelled`. Delivery increments it after the first committed terminal transition, never for intermediate retries, rollback, or duplicate commands. All three counters are registered at zero; OTLP may omit an outcome series until it records a measurement. In a controlled test with no cancellations, an absent cancellation series means zero, while the expected success/dead series must still be present with their exact counts. This is best-effort process telemetry: a crash between commit and recording can lose an increment, and process restarts reset counters. SQL history remains authoritative.

The dashboard has eight panels: HTTP request rate; HTTP 5xx rate; HTTP p50/p95/p99 latency; webhook attempt rate; webhook attempt outcome rates; webhook p50/p95/p99 latency; current finalized-delivery counters by outcome (including cancellation); and oldest unpublished dispatch/completion outbox age. Rates use Grafana's adaptive rate interval. Percentiles require exported buckets and enough observations. The finalization stat shows currently reported counters, not a lifetime total or a selected-window increase. Logs remain available in Explore → Loki.

Final acceptance scenarios are one event/two successful endpoints, two transient failures followed by success, retry exhaustion, and duplicate terminal commands. Verify their traces, lifecycle logs and counter changes together. Additional custom spans, instruments and infrastructure are outside this scope.

Run the final acceptance suite against separately built images (using a tag such as `observability-verification`):

```bash
python3 scripts/container_smoke.py --tag observability-verification --observability
```

This optional suite starts a disposable stack on private/dynamic ports with OTLP enabled. It verifies the HTTPS UI/auth flow, two successful destinations, success on attempt three, dead on attempt three, correlated Loki records, Tempo trace identity, and Prometheus finalization counters. Re-publishing terminal dispatch commands must leave both attempt history and counters unchanged. Test-only loopback webhook destinations and a one-second retry delay are applied to both services. Only the disposable stack and its volumes are removed. Evidence is saved under ignored `.local/security/reports/observability-smoke.json`. PostgreSQL-backed `DeliveryClaimDatabaseTest` separately exercises rollback and duplicate handling with real transactions.

Verified locally on 2026-12-12: 187 default Java tests, five PostgreSQL claim/rollback tests, 12 deployment-script tests, and the optional Docker observability suite passed. The Docker suite observed three successful and one dead terminal delivery, eight HTTP attempts, one connected delivery trace per event, and five correlated lifecycle records per scenario. Republished terminal dispatch messages added no attempts or finalizations. All eight dashboard panels' PromQL expressions were accepted by Prometheus. Verification used separate containers/volumes and did not recreate the existing local demo applications.

Expiration counts as `dead`; manual cancellation counts as `cancelled`, only after the first committed terminal transition. The lifecycle recovery path uses the existing counter and completion logs; it adds no custom spans or independent terminal ownership.

### Status-outbox backlog after intermediate updates

The existing `barb_relay.completion_outbox.oldest_unpublished_age` metric name is retained for dashboard compatibility. Its query now includes both legacy `delivery.completed` and new `delivery.status.updated` messages on the status exchange, while still excluding webhook retry commands. It measures pending status publication, including intermediate attempts.
