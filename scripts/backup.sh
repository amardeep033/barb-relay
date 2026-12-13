#!/usr/bin/env bash
# Back up the deployment database in PostgreSQL custom format; retain credentials separately.
set -euo pipefail
umask 077
source "$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)/deployment_common.sh"
BACKUP_DIR="${BARB_RELAY_BACKUP_DIR:-$DEPLOY_HOME/backups}"

if [[ "${1:-}" == --help ]]; then
  echo "Usage: $0 [backup | restore FILE --confirm-replace]"
  exit 0
fi
[[ -f "$ENV_FILE" ]] || { echo "Missing deployment environment file." >&2; exit 1; }
deployment_lock
case "${1:-backup}" in
  backup)
    mkdir -p "$BACKUP_DIR"
    archive="$(mktemp "$BACKUP_DIR/barb-relay-$(date -u +%Y%m%dT%H%M%SZ)-XXXXXX.dump")"
    temporary="$archive.partial"
    trap 'rm -f -- "$temporary"; [[ -s "$archive" ]] || rm -f -- "$archive"' EXIT
    "${COMPOSE[@]}" exec -T postgres sh -ec \
      'exec pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" --format=custom --no-owner --no-acl' > "$temporary"
    # Inspect the archive before declaring the backup usable.
    "${COMPOSE[@]}" exec -T postgres pg_restore --list < "$temporary" >/dev/null
    mv -- "$temporary" "$archive"
    echo "Database backup verified: $archive"
    ;;
  restore)
    [[ $# == 3 && "$3" == --confirm-replace && -s "$2" ]] || {
      echo "Usage: $0 restore FILE --confirm-replace" >&2; exit 1;
    }
    "${COMPOSE[@]}" exec -T postgres pg_restore --list < "$2" >/dev/null
    # Stop application writers; leave them stopped if restoration fails.
    "${COMPOSE[@]}" stop nginx core delivery
    "${COMPOSE[@]}" exec -T postgres sh -ec \
      'exec pg_restore -U "$POSTGRES_USER" -d "$POSTGRES_DB" --clean --if-exists --exit-on-error --single-transaction --no-owner --no-acl' < "$2"
    echo "Database restored. Verify schema/image compatibility before starting the applications."
    ;;
  *) echo "Unknown command. Use --help." >&2; exit 1 ;;
esac
