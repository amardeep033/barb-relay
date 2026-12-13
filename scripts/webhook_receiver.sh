#!/usr/bin/env bash
# Local test receiver; Core and Delivery require WEBHOOK_ALLOW_LOOPBACK=true.
set -euo pipefail
PROJECT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
DELIVERY_CONTAINER="${DELIVERY_CONTAINER:-barb-relay-delivery-1}"
if [[ "$(docker inspect --format '{{.State.Running}}' "$DELIVERY_CONTAINER" 2>/dev/null)" != true ]]; then
  echo "Delivery is not running: $DELIVERY_CONTAINER" >&2
  exit 1
fi
printf '%s\n' 'Receiver: http://127.0.0.1:19093/webhook' 'Other paths: /retry-twice and /always-fail' 'Ctrl+C stops it. Restart this script if Delivery is recreated.'
# Share Delivery’s loopback interface without exposing a host port.
exec docker run --rm --init --name barb-relay-test-receiver \
  --network "container:$DELIVERY_CONTAINER" \
  -e WEBHOOK_PRINT_REQUESTS=true \
  -v "$PROJECT_DIR/scripts/tests/smoke_webhook.py:/receiver.py:ro" \
  python:3.13-alpine python -u /receiver.py
