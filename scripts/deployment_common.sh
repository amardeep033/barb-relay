#!/usr/bin/env bash
# Shared paths for source checkouts and source-free production releases.
PROJECT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)"
ARTIFACT_RELEASE=false
if [[ -f "$PROJECT_DIR/release.json" ]]; then
  ARTIFACT_RELEASE=true
  DEPLOY_HOME="${BARB_RELAY_HOME:-$(cd -- "$PROJECT_DIR/../.." && pwd -P)}"
  export BARB_RELAY_RELEASE_DIR="$PROJECT_DIR"
  metadata="$(python3 "$PROJECT_DIR/scripts/release.py" metadata "$PROJECT_DIR")"
  mapfile -t release_values <<< "$metadata"
  [[ ${#release_values[@]} == 8 ]] || { echo "Incomplete release metadata." >&2; exit 1; }
  export IMAGE_TAG="${release_values[0]}" IMAGE_REPOSITORY_PREFIX="${release_values[2]}"
  [[ "$PROJECT_DIR" == "$DEPLOY_HOME/releases/$IMAGE_TAG" ]] || {
    echo "Install the release beneath BARB_RELAY_HOME/releases before using it." >&2; exit 1;
  }
  export COMPOSE_PROFILES="" OTEL_JAVAAGENT_ENABLED=false
  ENV_FILE="${BARB_RELAY_ENV_FILE:-$DEPLOY_HOME/infra/.env}"
  COMPOSE=(docker compose --project-name barb-relay --project-directory "$DEPLOY_HOME/infra"
    --env-file "$ENV_FILE" -f "$PROJECT_DIR/infra/compose.runtime.json")
  [[ -z "${BARB_RELAY_COMPOSE_OVERRIDE:-}" ]] || { echo "Production bundles do not accept Compose overrides." >&2; exit 1; }
else
  DEPLOY_HOME="$PROJECT_DIR"
  ENV_FILE="${BARB_RELAY_ENV_FILE:-$PROJECT_DIR/infra/.env}"
  COMPOSE=(docker compose --env-file "$ENV_FILE" -f "$PROJECT_DIR/infra/compose.yml" -f "$PROJECT_DIR/infra/compose.prod.yml")
  if [[ -n "${BARB_RELAY_COMPOSE_OVERRIDE:-}" ]]; then
    COMPOSE+=(-f "$BARB_RELAY_COMPOSE_OVERRIDE")
  fi
fi

deployment_lock() {
  if [[ "${BARB_RELAY_LOCK_HELD:-}" == 1 && -e /proc/$$/fd/9 ]]; then return; fi
  mkdir -p "$DEPLOY_HOME/.local"
  exec 9>"$DEPLOY_HOME/.local/deploy.lock"
  flock -n 9 || { echo "Another deployment or maintenance operation is running." >&2; exit 1; }
  export BARB_RELAY_LOCK_HELD=1
}
