# BarbRelay Contracts

[Project overview and setup](../README.md)

The shared Java library used by BarbRelay Core and BarbRelay Delivery. It defines the messages and infrastructure contracts the services use to communicate.

## Responsibilities

- Dispatch commands, cumulative delivery status snapshots, and shared delivery states.
- RabbitMQ exchange, queue, binding, and retry configuration.
- Protobuf definitions and generated gRPC types for status reconciliation.
- Shared HTTP header names and internal service-token handling.
- W3C trace-context persistence and restoration across outbox processing.
- Processing-retry publication that preserves logical message identity.

This module is built as a Maven dependency of both services. It has no standalone application process.

## Build

From the repository root:

```bash
mvn -pl barb-relay-contracts -am install
```

The Maven build generates the Java Protobuf and gRPC classes from the shared contract.

## Tests

```bash
mvn -pl barb-relay-contracts -am -Dsurefire.failIfNoSpecifiedTests=false test
```

| Area | What the tests verify |
| --- | --- |
| Messages | Dispatch/status JSON round trips, legacy completion compatibility, and accepted snapshot preservation across retries |
| Processing retries | Message and trace identity preservation, original-message isolation, and deferral without spending the retry budget |
| Broker topology | Retry delays and dead-letter routing back to the correct main queue |
| Internal credentials | Shared persisted credentials, configured credentials, and invalid-value rejection |
| Trace propagation | Restoring ended parents, trace-state preservation, mixed-row isolation, and missing or malformed context |

These tests use mocks and local fixtures; running Core, Delivery, RabbitMQ, or PostgreSQL is not required. Queue-configuration tests inspect declarations rather than exercise a live broker.

To run a single class:

```bash
mvn -pl barb-relay-contracts -am -Dsurefire.failIfNoSpecifiedTests=false test -Dtest=DeliveryContractsTest
```

## Related components

- [Core](../barb-relay-core/README.md)
- [Delivery](../barb-relay-delivery/README.md)
- [Technical documentation](../docs/architecture.md)
