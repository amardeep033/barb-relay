#!/usr/bin/env bash
# Manage the single-VPS deployment. No command deletes persistent volumes.
set -euo pipefail
PROJECT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
ENV_FILE="${BARB_RELAY_ENV_FILE:-$PROJECT_DIR/infra/.env}"
COMPOSE=(docker compose --env-file "$ENV_FILE" -f "$PROJECT_DIR/infra/compose.yml" -f "$PROJECT_DIR/infra/compose.prod.yml")
# Optional local override is explicit; production continues to use the committed Compose model.
if [[ -n "${BARB_RELAY_COMPOSE_OVERRIDE:-}" ]]; then
  COMPOSE+=(-f "$BARB_RELAY_COMPOSE_OVERRIDE")
fi

usage() {
  echo "Usage: $0 {init|config|deploy [--pull]|status|stop|observability-stop|rollback IMAGE_TAG|renew-tls}"
  echo "Use BARB_RELAY_ENV_FILE to select a different deployment environment file."
}

if [[ "${1:-}" == "--help" || $# == 0 ]]; then usage; exit 0; fi
if [[ "$1" == init ]]; then
  command -v openssl >/dev/null || { echo "OpenSSL is required." >&2; exit 1; }
  umask 077
  mkdir -p "$PROJECT_DIR/infra/secrets" "$PROJECT_DIR/.local"
  chmod 700 "$PROJECT_DIR/infra/secrets"
  if [[ ! -f "$ENV_FILE" ]]; then
    cp "$PROJECT_DIR/infra/.env.example" "$ENV_FILE"
    chmod 600 "$ENV_FILE"
  fi
  # Existing credentials are never replaced. File readability is needed by non-root Java containers;
  # the parent directory remains accessible only to the deployment user on the host.
  for key in signing auth internal grafana-admin; do
    file="$PROJECT_DIR/infra/secrets/$key.key"
    if [[ ! -f "$file" ]]; then
      if [[ "$key" == internal || "$key" == grafana-admin ]]; then
        openssl rand -base64 32 | tr '+/' '-_' > "$file"
      else
        openssl rand -base64 32 > "$file"
      fi
      chmod 644 "$file"
    fi
  done
  certificate="$PROJECT_DIR/infra/secrets/grpc.crt"
  private_key="$PROJECT_DIR/infra/secrets/grpc.key"
  if [[ -f "$certificate" && ! -f "$private_key" || ! -f "$certificate" && -f "$private_key" ]]; then
    echo "Incomplete existing gRPC key pair; restore its missing file before continuing." >&2; exit 1
  fi
  if [[ ! -f "$certificate" ]]; then
    openssl req -x509 -newkey rsa:3072 -nodes -days 365 -subj /CN=delivery \
      -addext subjectAltName=DNS:delivery -addext extendedKeyUsage=serverAuth \
      -keyout "$private_key" -out "$certificate" >/dev/null 2>&1
    chmod 644 "$private_key" "$certificate"
  fi
  echo "Local deployment credentials prepared without overwriting existing keys."
  echo "Edit $ENV_FILE and install your public TLS fullchain.pem and privkey.pem in infra/secrets/."
  echo "Keep these keys with encrypted off-host backups; signing-key loss prevents decryption of accepted work."
  exit 0
fi

[[ -f "$ENV_FILE" ]] || { echo "Missing deployment environment. Run: $0 init" >&2; exit 1; }
docker compose version >/dev/null
case "$1" in
  config) "${COMPOSE[@]}" config --quiet ;;
  status) "${COMPOSE[@]}" ps ;;
  observability-stop)
    "${COMPOSE[@]}" --profile observability stop collector loki tempo prometheus grafana
    ;;
  stop) "${COMPOSE[@]}" stop ;;
  renew-tls)
    # Replace the certificate files on the host before recreating the proxy's file mounts.
    "${COMPOSE[@]}" run --rm --no-deps nginx nginx -t
    "${COMPOSE[@]}" up -d --no-deps --force-recreate --wait nginx
    ;;
  deploy)
    [[ $# == 1 || ( $# == 2 && "$2" == --pull ) ]] || { usage >&2; exit 1; }
    if [[ "${2:-}" == --pull ]]; then
      [[ "${IMAGE_TAG:-}" =~ ^sha-[0-9a-f]{40}(-[0-9]+-[0-9]+)?$ && "${IMAGE_REPOSITORY_PREFIX:-}" =~ ^ghcr\.io/[a-z0-9][a-z0-9._/-]*/$ ]] || {
        echo "Registry deployment requires IMAGE_TAG=sha-<full SHA>[-<run id>-<attempt>] and IMAGE_REPOSITORY_PREFIX=ghcr.io/<owner>/<repository>/." >&2
        exit 1
      }
      [[ "$IMAGE_TAG" == "sha-$(git -C "$PROJECT_DIR" rev-parse HEAD)" || "$IMAGE_TAG" == "sha-$(git -C "$PROJECT_DIR" rev-parse HEAD)-"* ]] || {
        echo "Image revision must match the checked-out deployment configuration." >&2; exit 1;
      }
    fi
    if [[ -n "$(git -C "$PROJECT_DIR" status --porcelain --untracked-files=normal)" ]]; then
      echo "Commit or resolve repository changes before deploying a revision-tagged image." >&2; exit 1
    fi
    if grep -Eq 'CHANGE_ME|barbrelay\.example\.com' "$ENV_FILE"; then
      echo "Replace domain/password placeholders in $ENV_FILE before deployment." >&2; exit 1
    fi
    "${COMPOSE[@]}" config --quiet
    export IMAGE_TAG="${IMAGE_TAG:-$(git -C "$PROJECT_DIR" rev-parse --short=12 HEAD)}"
    if [[ "${2:-}" == --pull ]]; then
      # Pull every application before modifying the running stack. A partial publication cannot deploy.
      "${COMPOSE[@]}" pull core delivery ui
    else
      "${COMPOSE[@]}" build --pull
    fi
    "${COMPOSE[@]}" run --rm --no-deps nginx nginx -t
    # Back up before restarting applications against a possibly changed startup schema.
    if [[ -n "$("${COMPOSE[@]}" ps -q --status running postgres)" ]]; then
      BARB_RELAY_ENV_FILE="$ENV_FILE" "$PROJECT_DIR/scripts/backup.sh" backup
    fi
    "${COMPOSE[@]}" up -d --no-build --wait --wait-timeout 240
    mkdir -p "$PROJECT_DIR/.local"
    printf '%s\n' "$IMAGE_TAG" > "$PROJECT_DIR/.local/deployed-image-tag"
    echo "Deployment healthy: $IMAGE_TAG"
    ;;
  rollback)
    [[ $# == 2 && "$2" =~ ^[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}$ ]] || { usage >&2; exit 1; }
    export IMAGE_TAG="$2"
    # Use cached images when present; registry-backed deployments can recover a retained tag remotely.
    "${COMPOSE[@]}" pull --policy missing core delivery ui
    echo "Rolling back application images only; database compatibility must be checked separately."
    "${COMPOSE[@]}" up -d --no-build --wait --wait-timeout 240
    mkdir -p "$PROJECT_DIR/.local"
    printf '%s\n' "$IMAGE_TAG" > "$PROJECT_DIR/.local/deployed-image-tag"
    ;;
  *) usage >&2; exit 1 ;;
esac
