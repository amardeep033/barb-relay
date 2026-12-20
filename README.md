# BarbRelay

A webhook delivery platform for accepting events, delivering them to subscribed endpoints, and tracking each delivery from submission to completion.

BarbRelay separates event management from delivery execution. A dashboard provides workspace administration, endpoint configuration, delivery history, and replay of eligible failed deliveries. The public landing page at `/` links to consumer integration guides at `/docs`; account access is available at `/sign-in` and `/sign-up`.

## Features

- **Event routing:** applications, event types, and endpoint subscriptions with idempotent event acceptance.
- **Reliable processing:** transactional outboxes, broker confirmations, inbox deduplication, bounded retries, and dead-letter queues.
- **Signed webhooks:** destination-specific signatures and encrypted signing credentials.
- **Delivery controls:** shared endpoint rate limits, concurrency limits, timeouts, and circuit breaking.
- **Workspace access:** company accounts, administrator and member roles, application permissions, and audit history.
- **Operational visibility:** distributed traces across both services and outboxes, correlated logs, and application metrics.
- **Recovery:** delivery replay and periodic reconciliation of completed deliveries.

## 🌱 Project Origins

> **Started small, evolved into a distributed system.**
>
> BarbRelay began as a webhook delivery experiment in my [Java Playground](https://github.com/amardeep033/Java-Playground/tree/main/4_project) repository.
>
> As the project grew into a multi-tenant delivery platform, I moved it into this dedicated repository for independent development, testing, documentation, and deployment.
>
> 📜 **[Explore the original project and its development history](https://github.com/amardeep033/Java-Playground/commits/main/4_project)**

## Architecture

```mermaid
flowchart LR
    UI[Dashboard] --> Core[BarbRelay Core]
    Client[Event producer] --> Core
    Core --> Dispatch[Dispatch outbox]
    Dispatch --> MQ[RabbitMQ]
    MQ --> Delivery[BarbRelay Delivery]
    Delivery --> Endpoint[Webhook endpoints]
    Delivery --> Completion[Completion outbox]
    Completion --> Status[RabbitMQ]
    Status --> Core
    Core -. Completion reconciliation over gRPC .-> Delivery
```

PostgreSQL stores business records and outgoing messages. Redis coordinates rate limits, endpoint concurrency, and circuit state. Each accepted event can create independent deliveries for multiple subscribed endpoints.

Delivery processing is at least once: retries and recovery can repeat a webhook request. Receivers should deduplicate using the stable delivery identity supplied with each request.

## Repository

| Component | Responsibility |
| --- | --- |
| [Core](barb-relay-core/README.md) | Event acceptance, workspace management, delivery projections, and reconciliation |
| [Delivery](barb-relay-delivery/README.md) | Signed webhook execution, delivery controls, retries, and completion reporting |
| [Contracts](barb-relay-contracts/README.md) | Shared messages, broker topology, Protobuf contracts, and propagation utilities |
| [UI](barb-relay-ui/README.md) | Configuration and monitoring dashboard |

The backend uses Java 21, Spring Boot 4, PostgreSQL, RabbitMQ, Redis, and gRPC. The frontend uses React, TypeScript, and Vite. OpenTelemetry Collector, Loki, Tempo, Prometheus and Grafana provide unified telemetry; custom metrics use Micrometer.

## Getting started

### Prerequisites

- Docker Engine with Docker Compose 2.24.4 or newer and the Docker Buildx plugin for builds.
- OpenSSL for initial local credentials and certificates.
- Java 21/Maven and the Node version in [barb-relay-ui/.nvmrc](barb-relay-ui/.nvmrc) only when building or testing outside containers.

Run commands from the repository root.

### Start locally

Follow the [deployment guide](docs/deployment.md#configuration-and-observability) to create `infra/.env.local`, set its passwords, and initialize credentials and a local TLS certificate. Existing credentials must be preserved.

```bash
docker compose --env-file infra/.env.local -f infra/compose.yml up -d --build --wait
```

This starts PostgreSQL, RabbitMQ, Redis, both services, the UI, Nginx and the local observability stack. Open **https://localhost**, trust the local development certificate, and register a company account.

```bash
# Follow application logs.
docker compose --env-file infra/.env.local -f infra/compose.yml logs -f core delivery

# Stop containers while preserving their data.
docker compose --env-file infra/.env.local -f infra/compose.yml down
```

### Try a local webhook

The [test receiver](scripts/webhook_receiver.sh) provides success, retry recovery and repeated HTTP failure scenarios. Create the gitignored `.local/compose.receiver.yml`:

```yaml
services:
  core:
    environment:
      WEBHOOK_ALLOW_LOOPBACK: "true"
  delivery:
    environment:
      WEBHOOK_ALLOW_LOOPBACK: "true"
  ui:
    build:
      args:
        VITE_WEBHOOK_ALLOW_LOOPBACK: "true"
```

The UI flag is a build-time option; setting only a container environment variable does not change an existing bundle. Build the local UI and apply the override:

```bash
mkdir -p .local
docker compose --env-file infra/.env.local -f infra/compose.yml \
  -f .local/compose.receiver.yml up -d --build --wait core delivery ui
bash scripts/webhook_receiver.sh
```

Keep the receiver terminal open. Configure an endpoint at `http://127.0.0.1:19093/webhook` for success, `/retry-twice` for HTTP 503 on attempts one and two followed by 200, or `/always-fail` for repeated HTTP 503. The retry-recovery scenario requires at least three maximum attempts. Subscribe a test event type and submit a new event.

The receiver shares Delivery's network namespace; restart it whenever Delivery is recreated. Ctrl+C stops it. Both backend and UI loopback options are disabled by default; keep this override local. To restore strict UI validation, rebuild the UI without the override and recreate both backends without it. Existing accepted deliveries retain their destination snapshots.

## Build and test

The root [pom.xml](pom.xml) coordinates the Java modules and shares dependency and build configuration. Maven builds their dependencies in the required order.

```bash
# Build the backend and run the default Java tests.
mvn verify

# Run a module's tests, including required shared-contract tests.
mvn -pl barb-relay-contracts -am -Dsurefire.failIfNoSpecifiedTests=false test
mvn -pl barb-relay-core -am -Dsurefire.failIfNoSpecifiedTests=false test
mvn -pl barb-relay-delivery -am -Dsurefire.failIfNoSpecifiedTests=false test

# Run one Core test class.
mvn -pl barb-relay-core -am -Dsurefire.failIfNoSpecifiedTests=false test -Dtest=StatusListenerTest
```

CI runs `mvn -B verify` across all Java modules. The module commands above are optional local shortcuts. Default Java tests run without external infrastructure. Integration tests are opt-in and require dedicated test services and database configuration.

Frontend commands:

```bash
cd barb-relay-ui
npm ci
npm test
npm run build
```

## Observability

| Tool | Local address |
| --- | --- |
| Grafana: logs, traces and metrics | http://localhost:3000 |
| Prometheus | http://localhost:9090 |
| RabbitMQ Management | http://localhost:15672 |

Applications export independently configurable OTLP logs, traces and metrics to the Collector, which routes them to Loki, Tempo and Prometheus. Grafana provides their shared UI.

| Mode | Telemetry | Application logging |
| --- | --- | --- |
| Hosted VPS | Off; monitoring containers omitted | Console with Docker-managed rotation |
| Local Docker Compose | On with `infra/local.env.example` | Console with Docker-managed rotation |

See [observability](docs/observability.md) for the exact mode commands, switches and retention settings.

## Runtime scripts

Docker Compose manages application startup and shutdown. The remaining scripts cover a controlled webhook receiver, container smoke tests, security scans, deployment, certificate installation and backups. Module tests run directly through Maven and are included in CI. They do not replace Compose with host application processes.

## Hosting

A single-VPS Docker Compose deployment is defined in [`infra/`](infra/), with Nginx HTTPS ingress, persistent infrastructure volumes and private service networking. Application Dockerfiles live alongside their modules.

Pushes to `main` run tests, secret/vulnerability scans and a container smoke test, publish commit-tagged images to GHCR and deploy over SSH once the GitHub environment and VPS are configured. Feature branches and pull requests only run checks.

Production uses a verified deployment bundle and digest-pinned GHCR images; the VPS needs no Git checkout or application build tools. Start with the [deployment guide](docs/deployment.md) and [production checklist](docs/deployment-checklist.md) for prerequisites, domain/certificates, secret initialization, deployment, backups and rollback. Public hosting requires those host-specific settings. Local development uses the complete `infra/.env.local` configuration.

## Documentation

| Document | Contents |
| --- | --- |
| [Architecture](docs/architecture.md) | Components, ownership and delivery flow |
| [Design decisions](docs/design-decisions.md) | Implementation choices and trade-offs |
| [API](docs/api.md) | Customer, dashboard and operational interfaces |
| [Schema](docs/schema.md) | Data ownership, tables and transactional invariants |
| [Contracts](docs/contracts.md) | Messages, broker routes, gRPC and webhook signing |
| [Reliability](docs/reliability.md) | Retries, deduplication, reconciliation and recovery |
| [Security](docs/security.md) | Authentication, authorization and credential handling |
| [Observability](docs/observability.md) | Tracing, metrics and logs |
| [Benchmarks](docs/benchmarks.md) | Measured throughput, latency, scaling, backlog and crash recovery |
| [Deployment](docs/deployment.md) | Local operation and hosting requirements |
| [Retention](docs/retention.md) | Bounded manual cleanup and business-history limits |
| [Diagrams](docs/diagrams/) | Mermaid architecture and sequence sources |

Public registration throttling, emergency switches and certificate renewal are covered in the [deployment guide](docs/deployment.md#emergency-switches-and-shutdown).

## License

BarbRelay is available under the [MIT License](LICENSE).
