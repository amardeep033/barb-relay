# BarbRelay Delivery

[Project overview and setup](../README.md)

The webhook execution service for BarbRelay. Delivery consumes dispatch commands, sends signed requests to subscribed destinations, and publishes cumulative attempt/status snapshots to Core, including progress before terminal completion.

## Capabilities

- Signed webhook requests using the accepted destination configuration.
- Destination validation, request deadlines, and bounded response previews.
- Redis-backed endpoint rate limits, concurrency controls, and circuit breaking.
- Automatic webhook retries and separate processing-retry handling.
- Inbox deduplication and persisted delivery-attempt history.
- Transactional attempt/status outbox with broker-confirmed publication.
- An authenticated internal gRPC status feed (including intermediate retries) for reconciliation.
- Attempt-level traces, metrics, and correlated operational logs.

Delivery works with at-least-once messages and webhook requests. Stable delivery identities allow receivers to deduplicate repeated requests.

## Run locally

Complete the [repository setup](../README.md#getting-started), then start the Docker Compose stack from the repository root:

```bash
docker compose --env-file infra/.env.local -f infra/compose.yml up -d --build --wait
```

Open the dashboard at **https://localhost**. This component listens on port **8082** inside the private Docker network.

```bash
docker compose --env-file infra/.env.local -f infra/compose.yml logs -f delivery
```

Use Compose to manage the running services. See the [deployment guide](../docs/deployment.md) for credentials, certificates and configuration.

## Tests

```bash
mvn -pl barb-relay-delivery -am -Dsurefire.failIfNoSpecifiedTests=false test
```

The default suite covers delivery processing, webhook behavior, destination policy, endpoint controls, completion handling, and outbox tracing. Required shared-contract tests run in the same Maven reactor.

Run an individual test class with:

```bash
mvn -pl barb-relay-delivery -am -Dsurefire.failIfNoSpecifiedTests=false test -Dtest=DeliveryServiceTest
```

Live Redis, PostgreSQL, RabbitMQ, and gRPC integration tests are opt-in and use dedicated test configuration.

## Build

```bash
mvn -pl barb-relay-delivery -am package
```

Run build and test commands from the repository root.

## Related components

- [Contracts](../barb-relay-contracts/README.md)
- [Core](../barb-relay-core/README.md)
- [Technical documentation](../docs/architecture.md)

## Container deployment

The module Dockerfile is built with the repository root as its context. See the [single-VPS deployment guide](../docs/deployment.md) for the complete Compose stack, TLS, credentials and operational commands.
