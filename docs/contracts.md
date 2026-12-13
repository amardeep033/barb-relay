# Contracts

[Project overview](../README.md) · [Architecture](architecture.md) · [API](api.md)

These documents define the communication and coordination rules used by BarbRelay services, workers and webhook receivers.

| Contract | Contents |
| --- | --- |
| [RabbitMQ](contracts/rabbitmq.md) | Message schemas, routing, retry identity, acknowledgements and trace propagation |
| [Redis](contracts/redis.md) | Key namespaces, data structures, atomic scripts, rate limits, permits and circuit state |
| [gRPC](contracts/grpc.md) | Completion feed, cursor ordering, authentication, deadlines and errors |
| [Webhook](contracts/webhook.md) | Request body, headers, signatures, response outcomes and receiver deduplication |

## Ownership

The [Contracts Java module](../barb-relay-contracts/README.md) contains shared message definitions, broker topology, Protobuf definitions, headers and propagation/internal-token helpers. Redis scripts and key conventions remain in the services that own those controls.

## Shared identity

An event can create multiple destination deliveries. Automatic attempts retain delivery identity, while new retry commands receive new message IDs. Redelivery retains message identity. Each committed status sequence has one message identity shared by RabbitMQ and the gRPC feed. Cumulative snapshots include all attempts and retry state. Manual replay creates a new delivery linked to the original.

Business IDs retain meaning independently of trace sampling and retention. Trace/span IDs describe execution; they do not replace durable identity or grant authorization.

## Compatibility

Review payload fields and versions, broker bindings, Redis key layouts/script results, Protobuf field numbers and webhook signing rules before changing them. Sharing source definitions does not establish rolling-upgrade compatibility or exactly-once delivery.
