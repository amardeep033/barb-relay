# Manual database retention

[Deployment](deployment.md) · [Schema](schema.md) · [Security](security.md)

BarbRelay has no automatic business-history purge. For the public demo, review PostgreSQL size, Docker disk usage and backup size manually. Choose retention according to the data you actually need; the examples below are operational choices, not legal retention requirements. Do not delete data simply because a delivery is terminal.

## Before cleanup

1. Create a verified database backup with `bash scripts/backup.sh backup`; keep a protected copy outside the VPS, with the encryption/authentication material needed to use restored data.
2. Inspect table sizes and the oldest records. Pause new registration/ingestion if necessary; accepted workers continue, so stop both backends for maintenance that changes delivery history.
3. Use a database session with `lock_timeout = '2s'` and `statement_timeout = '10s'`. Delete in small batches and commit each batch. Inspect the affected count before repeating. Keep the backup until restoration has been verified.

```sql
SELECT schemaname, relname,
       pg_size_pretty(pg_total_relation_size(relid)) AS total_size
FROM pg_stat_user_tables
WHERE schemaname IN ('barb_relay_core', 'barb_relay_delivery')
ORDER BY pg_total_relation_size(relid) DESC;
```

## Bounded authentication-history cleanup

If a 90-day login-attempt history is sufficient for this demo, review the count first:

```sql
SELECT count(*) FROM barb_relay_core.login_attempts
WHERE attempted_at < now() - interval '90 days';
```

Then delete at most 1,000 old attempts per transaction:

```sql
BEGIN;
SET LOCAL lock_timeout = '2s';
SET LOCAL statement_timeout = '10s';
DELETE FROM barb_relay_core.login_attempts
WHERE id IN (
    SELECT id FROM barb_relay_core.login_attempts
    WHERE attempted_at < now() - interval '90 days'
    ORDER BY attempted_at LIMIT 1000
);
COMMIT;
```

Expired refresh-token families can be reviewed separately. Retain active families and their used-token history because it supports refresh-token reuse detection. Deleting an expired family requires deleting its child tokens first in the same transaction; there is no cascading deletion contract. Do not truncate authentication tables during normal operation.

## Delivery and audit history

Keep deliveries, attempts, event payloads and audit records together until an explicit archive/purge policy is designed. Core dispatch outbox snapshots are also used for cancellation and replay payload reconstruction, even after publication. Delivery status snapshots feed gRPC reconciliation; inbox/deduplication records protect against older broker redeliveries. Published outbox rows are therefore not disposable solely because their publication timestamp is old.

A future business-history purge must coordinate reconciliation checkpoints, maximum delivery lifetime, retry/redelivery windows, manual replay requirements, foreign keys and an archive. That work is deferred. For a completely replaceable local demo, a full environment reset is an explicit destructive action, not a retention job; never apply it to data you intend to keep.

After substantial bounded deletes, schedule ordinary `VACUUM (ANALYZE)` as appropriate. Do not use `VACUUM FULL` during normal serving because it rewrites and locks tables. Redis registration keys expire automatically; Docker logs retain their configured rotation limits. Database backups and observability volumes have independent disk/retention requirements.
