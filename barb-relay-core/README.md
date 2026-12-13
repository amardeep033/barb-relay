# BarbRelay Core

[Project overview and setup](../README.md)

The event-management service behind BarbRelay. Core accepts customer events, manages workspace configuration, and maintains the delivery state shown in the dashboard.

## Capabilities

- Company signup, dashboard sessions, roles, and application access.
- Application, API-key, event-type, and endpoint management.
- Idempotent event acceptance and routing to subscribed endpoints.
- Transactional dispatch outbox with broker-confirmed publication.
- Delivery and attempt history, operational summaries, and eligible delivery replay.
- Live attempt/status projections and periodic reconciliation with Delivery.
- Incoming-request history and audit records.

## Run locally

Complete the [repository setup](../README.md#getting-started), then start the Docker Compose stack from the repository root:

```bash
docker compose --env-file infra/.env.local -f infra/compose.yml up -d --build --wait
```

Open the dashboard at **https://localhost**. This component listens on port **8081** inside the private Docker network.

```bash
docker compose --env-file infra/.env.local -f infra/compose.yml logs -f core
```

Use Compose to manage the running services. See the [deployment guide](../docs/deployment.md) for credentials, certificates and configuration.

## Tests

```bash
mvn -pl barb-relay-core -am -Dsurefire.failIfNoSpecifiedTests=false test
```

The default suite covers event acceptance, access control, configuration workflows, delivery projections, completion handling, reconciliation, and outbox tracing. Required shared-contract tests run as part of the same Maven reactor.

Run an individual test class with:

```bash
mvn -pl barb-relay-core -am -Dsurefire.failIfNoSpecifiedTests=false test -Dtest=StatusListenerTest
```

Infrastructure integration tests are separate from the default suite and require dedicated test dependencies.

## Build

```bash
mvn -pl barb-relay-core -am package
```

Run build and test commands from the repository root.

## Related components

- [Contracts](../barb-relay-contracts/README.md)
- [Delivery](../barb-relay-delivery/README.md)
- [UI](../barb-relay-ui/README.md)
- [Technical documentation](../docs/architecture.md)

## Container deployment

The module Dockerfile is built with the repository root as its context. See the [single-VPS deployment guide](../docs/deployment.md) for the complete Compose stack, TLS, credentials and operational commands.
