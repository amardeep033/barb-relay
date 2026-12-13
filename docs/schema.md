# Data schema

[Project overview](../README.md) · [Reliability](reliability.md)

## Ownership

Core and Delivery use separate PostgreSQL schemas, `barb_relay_core` and `barb_relay_delivery`. IDs cross service boundaries as contract values; Delivery does not require foreign keys into Core. Delivery owns execution state; Core owns customer-facing projections.

The checked-in SQL is authoritative for columns, types, constraints and indexes:

- [Core schema SQL](../barb-relay-core/src/main/resources/db/schema.sql)
- [Delivery schema SQL](../barb-relay-delivery/src/main/resources/db/schema.sql)

## Core tables

| Table | Purpose |
| --- | --- |
| `barb_relay_core.clients` | Company ownership boundary. |
| `barb_relay_core.login_guards` | Serialized login-throttling and lockout state. |
| `barb_relay_core.outbox_messages` | Pending dispatch/retry/completion payload, claim state and W3C context. |
| `barb_relay_core.users` | Company accounts, roles and credential hashes. |
| `barb_relay_core.applications` | Application ownership and activation. |
| `barb_relay_core.audit_logs` | Committed, sanitized configuration and account change history. |
| `barb_relay_core.endpoints` | Destination configuration and encrypted signing credentials. |
| `barb_relay_core.event_types` | Application event vocabulary. |
| `barb_relay_core.login_attempts` | Authentication outcome history. |
| `barb_relay_core.refresh_token_families` | Refresh lifetime and family revocation. |
| `barb_relay_core.refresh_tokens` | Hashed rotating refresh tokens. |
| `barb_relay_core.workspace_members` | User-to-application access mappings. |
| `barb_relay_core.api_keys` | Hashed application credentials and revocation. |
| `barb_relay_core.endpoint_event_types` | Endpoint subscriptions. |
| `barb_relay_core.incoming_requests` | Sanitized submission history, including rejections. |
| `barb_relay_core.received_events` | Accepted event payload, idempotency key and request hash. |
| `barb_relay_core.delivery_projections` | Core delivery read model and replay linkage. |
| `barb_relay_core.replay_requests` | Replay idempotency and resulting delivery identity. |
| `barb_relay_core.status_inbox` | Handled attempt/status message identities. |
| `barb_relay_core.delivery_attempt_projections` | Imported attempt history for dashboard reads. |
| `barb_relay_core.reconciliation_cursors` | Committed ordered status-feed checkpoint. |

## Delivery tables

| Table | Purpose |
| --- | --- |
| `barb_relay_delivery.deliveries` | Authoritative delivery snapshot, state and finalization cursor. |
| `barb_relay_delivery.delivery_attempts` | Committed attempt outcomes and bounded response previews. |
| `barb_relay_delivery.delivery_inbox` | Committed command-message deduplication. |
| `barb_relay_delivery.outbox_messages` | Pending dispatch/retry/completion payload, claim state and W3C context. |

## Identity and invariants

One accepted event can produce multiple destination deliveries. Initial deliveries are unique per event/endpoint; manual replay creates a new delivery and records its source. Automatic attempts retain the delivery identity.

Outbox IDs are logical message IDs. Delivery inbox and status inbox primary keys suppress already committed processing. Attempt identities pair delivery ID with attempt number. Terminal delivery consistency is constrained in SQL; final records carry a stable completion ID and finalization timestamp.

## Transactions and indexes

Core commits accepted event, initial projections and dispatch outbox together. Delivery first commits a short ownership claim (`processing_claim_token`, `processing_claim_until`) on its delivery row. HTTP runs without a database transaction. Token-fenced finalization commits attempt result, execution state, inbox marker, claim release and status outbox and any retry command together. Reconciliation commits projection changes and cursor advancement together.

Pending-outbox indexes support available/unpublished claims. The `(updated_at,id)` partial index for `status_sequence>0` supports latest-status keyset reads, including retry-scheduled deliveries. Dashboard indexes support application, status and time-based history access. Query plans and capacity must be measured on the target dataset.

## Schema initialization

Both services execute `db/schema.sql` at startup. Fresh-install definitions coexist with idempotent `ALTER TABLE ... ADD COLUMN IF NOT EXISTS` upgrades for trace context and delivery processing claims. This is not a complete versioned migration system; existing-database upgrades need explicit verification.

Configuration and account resources use soft deletion where implemented. Business history and customer payloads remain persisted independently of telemetry retention. Retention, backup and restoration are deployment responsibilities.

## Delivery lifecycle additions

- `barb_relay_delivery.deliveries.expires_at`: immutable absolute deadline from the accepted command; existing rows backfill from command `createdAt` + 24 hours.
- `barb_relay_delivery.deliveries.cancel_requested`: durable cancellation intent, coordinated with the processing claim.
- `barb_relay_core.delivery_projections.cancellation_requested_at`: time Core queued cancellation; not an authoritative terminal decision.

Both status constraints accept `CANCELLED`; Delivery's final-state constraint includes it. The partial `(expires_at,id)` index covers nonterminal expiration scans. Zero-attempt finalization advances status sequence without inserting an attempt. Terminal reasons use `last_error`; actual HTTP errors remain in attempt history. Startup SQL includes fresh-schema definitions and idempotent column/backfill/constraint upgrades.

## Intermediate status projection additions

Delivery `status_message_id` identifies the latest committed attempt/control snapshot; terminal `completion_message_id` remains for legacy consistency constraints and matches the terminal status ID. Existing nonterminal rows receive an ID during the idempotent startup upgrade. `updated_at` is now the commit-ordered status feed position; claim/deferral-only changes do not update it. `finalized_at` still records terminal finalization only.

Core adds nullable `max_attempts` and `next_attempt_at` and accepts `RETRY_SCHEDULED`. Fresh acceptance/replay captures the configured budget; upgrade backfill reads the original dispatch payload. A new `barb-relay-delivery-status` cursor starts at epoch without rewriting the old completion cursor. Its timestamp column retains the legacy name `finalized_at` for schema compatibility.
