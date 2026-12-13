#!/usr/bin/env bash
# Certbot deploy hook: validate renewed material, install it privately and recreate Nginx file mounts.
set -euo pipefail
umask 077
PROJECT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
ENV_FILE="${BARB_RELAY_ENV_FILE:-$PROJECT_DIR/infra/.env}"
LINEAGE="${1:-${RENEWED_LINEAGE:-}}"
[[ -n "$LINEAGE" && -r "$LINEAGE/fullchain.pem" && -r "$LINEAGE/privkey.pem" ]] || {
  echo "Provide a Certbot lineage directory containing fullchain.pem and privkey.pem." >&2; exit 1;
}
COMPOSE=(docker compose --env-file "$ENV_FILE" -f "$PROJECT_DIR/infra/compose.yml" -f "$PROJECT_DIR/infra/compose.prod.yml")
if [[ -n "${BARB_RELAY_COMPOSE_OVERRIDE:-}" ]]; then COMPOSE+=(-f "$BARB_RELAY_COMPOSE_OVERRIDE"); fi
CONFIG="$("${COMPOSE[@]}" config --format json)"
mapfile -t SETTINGS < <(python3 -c 'import json,sys; c=json.load(sys.stdin); print(c["services"]["nginx"]["environment"]["DOMAIN_NAME"]); print(c["secrets"]["nginx_certificate"]["file"]); print(c["secrets"]["nginx_private_key"]["file"])' <<< "$CONFIG")
[[ ${#SETTINGS[@]} == 3 ]] || { echo "Unable to resolve deployment TLS settings." >&2; exit 1; }
DOMAIN="${SETTINGS[0]}"
CERTIFICATE="${SETTINGS[1]}"
PRIVATE_KEY="${SETTINGS[2]}"
# A host-wide Certbot hook may be invoked for an unrelated certificate.
openssl x509 -in "$LINEAGE/fullchain.pem" -noout -checkend 86400 >/dev/null
# x509 -checkhost can return success on a mismatch; verify enforces the hostname.
if ! openssl verify -partial_chain -trusted "$LINEAGE/fullchain.pem" \
    -verify_hostname "$DOMAIN" "$LINEAGE/fullchain.pem" >/dev/null 2>&1; then
  echo "Renewed certificate does not cover this application; skipped."
  exit 0
fi
CERTIFICATE_KEY="$(openssl x509 -in "$LINEAGE/fullchain.pem" -pubkey -noout | openssl pkey -pubin -outform DER | openssl dgst -sha256)"
PRIVATE_PUBLIC_KEY="$(openssl pkey -in "$LINEAGE/privkey.pem" -pubout -outform DER | openssl dgst -sha256)"
[[ "$CERTIFICATE_KEY" == "$PRIVATE_PUBLIC_KEY" ]] || { echo "Certificate and private key do not match." >&2; exit 1; }
CERTIFICATE_TEMP="$(mktemp "${CERTIFICATE}.XXXXXX")"
PRIVATE_KEY_TEMP="$(mktemp "${PRIVATE_KEY}.XXXXXX")"
trap 'rm -f -- "$CERTIFICATE_TEMP" "$PRIVATE_KEY_TEMP"' EXIT
cp -- "$LINEAGE/fullchain.pem" "$CERTIFICATE_TEMP"
cp -- "$LINEAGE/privkey.pem" "$PRIVATE_KEY_TEMP"
chmod 644 "$CERTIFICATE_TEMP"
chmod 600 "$PRIVATE_KEY_TEMP"
# Atomic replacements keep the running container on its old inodes until the checked recreation.
mv -- "$CERTIFICATE_TEMP" "$CERTIFICATE"
mv -- "$PRIVATE_KEY_TEMP" "$PRIVATE_KEY"
BARB_RELAY_ENV_FILE="$ENV_FILE" bash "$PROJECT_DIR/scripts/deploy.sh" renew-tls
echo "Renewed TLS certificate installed for $DOMAIN."
