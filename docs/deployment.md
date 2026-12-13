# Deployment

[Project overview](../README.md) · [Security](security.md) · [Reliability](reliability.md)

## Target and scope

The deployment target is one Linux VPS running Docker Engine and Docker Compose **2.24.4 or newer**, with Nginx as the public HTTPS ingress. The repository supplies application Dockerfiles, a base Compose model, production overrides, database backup/restore commands and CI/CD workflows. The unified observability pipeline is optional.

A live deployment still requires a server, domain/DNS, valid public TLS certificate and host-managed secrets. Adding these files does not mean a public instance has been provisioned. CPU/memory limits are initial allocations, not benchmark results or a hosting-capacity guarantee.

## Infrastructure layout

```text
infra/
├── compose/
│   ├── postgres.compose.yml
│   ├── rabbitmq.compose.yml
│   ├── redis.compose.yml
│   └── otel.compose.yml
├── observability/
│   ├── collector.yml
│   ├── loki.yml
│   ├── tempo.yml
│   ├── prometheus.yml
│   └── grafana/
├── nginx/
│   └── barb-relay.conf
├── compose.yml
├── compose.prod.yml
└── .env.example
```

The base model reuses infrastructure services through Compose `extends` and explicitly declares their referenced volumes. The base model bounds Docker console logs; production overrides add restart policies and resource limits. Java image builds use the repository root as context so Maven can build the parent and Contracts dependency. Runtime Java processes run as UID 10001.

`prometheus.yml` scrapes the Collector. Applications run through Compose and reach the Collector through private service DNS. The loopback OTLP receiver also supports isolated development tests.

## First deployment

Install Docker Engine, the Compose plugin, Git and OpenSSL on the VPS. Clone the repository and run from its root:

```bash
bash scripts/deploy.sh init
```

This copies `infra/.env.example` to `infra/.env` if absent, generates signing/JWT/internal credentials, generates a Grafana admin password, and creates a private completion-feed certificate for DNS name `delivery`. Existing files are not overwritten. The internal certificate expires after one year; monitor and rotate it before expiry.

Edit `infra/.env`: set the public domain and unique PostgreSQL, RabbitMQ and Redis passwords. Default placeholders are rejected by the deploy command. The scripts do not source this file as shell code; Compose reads it through `--env-file`.

Install a valid public full-chain certificate at `infra/secrets/fullchain.pem` and its private key at `infra/secrets/privkey.pem`, or set the file paths in `infra/.env`. Obtain and renew public certificates using the host's chosen certificate-management process. Certificate issuance is not automated by this repository.

The deployment secrets directory is mode 0700. Java-mounted credential files are readable by the non-root runtime, while their parent directory restricts host access. Keep the environment file and public TLS private key private. Compose mounts only the secrets needed by each service.

Do not generate replacement signing keys when restoring an existing database: the original encryption key is required to decrypt accepted delivery credentials. Back up credentials separately in encrypted off-host storage.

Validate configuration and deploy:

```bash
bash scripts/deploy.sh config
# Complete GitHub/VPS setup below, then push to main or run the Deploy workflow.
bash scripts/deploy.sh status
```

Automated deployment pulls commit-tagged application images from GHCR, backs up an already-running database, and waits for service health. The VPS needs no Java, Maven or Node build environment. A failed pull or backup prevents container restart; a failed health gate reports failure without recording success. There is no automatic rollback or volume deletion. `bash scripts/deploy.sh deploy` remains available for deliberate local image builds; GitHub uses `deploy --pull`.

## Networking and security

Nginx publishes ports 80 and 443. HTTP redirects to the configured HTTPS domain. It serves the compiled frontend through the UI container and proxies `/api/` to Core with replacement forwarding headers. Core trusts forwarding headers only within this topology; do not publish Core directly.

PostgreSQL, RabbitMQ, Redis, Core, Delivery, management listeners and gRPC have no published host ports in the aggregate deployment. Management listeners expose health on the private container interface; metrics are exported over OTLP. The default Compose bridge isolates these services from direct public ingress; also configure the host firewall for SSH/HTTP/HTTPS only.

Core connects to `delivery:9092` with TLS, trusting the configured internal certificate. Delivery binds gRPC to its container interface with the corresponding certificate/private key. Secure dashboard cookies are enabled and development loopback webhook destinations remain disabled.

PostgreSQL initializes the configured database/user in a fresh named volume; that bootstrap account owns the application data and is not a separately provisioned least-privilege role. A deployment handling real customer data should separate administrative and application privileges. Bootstrap variables do not rotate credentials in existing database or broker volumes.

## Configuration and observability

[infra/.env.example](../infra/.env.example) lists deployment settings and secret paths. Application-specific defaults remain in [Core properties](../barb-relay-core/src/main/resources/application.properties) and [Delivery properties](../barb-relay-delivery/src/main/resources/application.properties).

The hosted VPS uses telemetry-off defaults: `OTEL_JAVAAGENT_ENABLED=false`, all exporters `none`, and an empty `COMPOSE_PROFILES`. The monitoring stack is provided for local demonstrations and is not required on the VPS. Both Docker modes use console output with Docker-managed rotation (10 MB × three files per container), defined in the base Compose file. Applications do not create log files or mount log volumes.

For local Docker, copy the complete [local.env.example](../infra/local.env.example) to `infra/.env.local` and set its database/broker/Redis passwords. Initialize credentials with `BARB_RELAY_ENV_FILE="$PWD/infra/.env.local" bash scripts/deploy.sh init`. The local file already sets `DOMAIN_NAME=localhost`; it does not require `infra/.env`. Use exactly one environment file per command: `infra/.env` for the VPS or `infra/.env.local` for local Docker. Provide a local development certificate before starting:

```bash
# Local testing only: this certificate is not publicly trusted.
openssl req -x509 -newkey rsa:2048 -nodes -days 30 -subj /CN=localhost \
  -addext subjectAltName=DNS:localhost,IP:127.0.0.1 \
  -keyout infra/secrets/privkey.pem -out infra/secrets/fullchain.pem

docker compose --env-file infra/.env.local \
  -f infra/compose.yml up -d --build --wait
```

Generate a development certificate only for a new local setup; never overwrite an installed production certificate/key. The independent local environment file enables all OTLP exporters, the agent, full local sampling and monitoring containers. Visit `https://localhost` and explicitly trust the development certificate in your local environment. Use `compose.prod.yml` only when its VPS resource/restart settings are desired; console log rotation also works without it.

Grafana (3000), Collector OTLP HTTP (4318) and Prometheus (9090) bind to host loopback. Loki and Tempo remain private. Deployment initialization generates the Grafana password at `infra/secrets/grafana-admin.key`; changing this initial file does not rotate an existing Grafana account.

If telemetry is enabled on a VPS later, explicitly set `OTEL_JAVAAGENT_ENABLED=true`, the desired exporters and `COMPOSE_PROFILES=observability`. Recreate applications after configuration changes. Before disabling a running monitoring stack, disable exports, recreate applications and run `bash scripts/deploy.sh observability-stop`. Clearing the profile alone does not stop existing containers.

Loki/Tempo retain 72 hours in local named volumes, Prometheus seven days, and Grafana keeps its own state volume. Database backups do not include these optional monitoring volumes. Old application file-log volumes from the previous configuration remain unmounted; remove them individually only after deciding whether their contents are needed. Never use volume-wide cleanup to migrate logging.

Application launch scripts have been retired in favor of Compose. Optional direct JVM tests can still use the `local-files` logging profile; see [observability](observability.md).

## Database backup and restore

```bash
bash scripts/backup.sh backup
```

Backups use PostgreSQL custom format with both application schemas and are checked with `pg_restore --list`. Files are written with restricted permissions to ignored `backups/`; override the directory with `BARB_RELAY_BACKUP_DIR`. Schedule the command on the host and copy backups to encrypted off-host storage. The script does not schedule jobs, expire archives, back up broker volumes or archive secrets.

Restore only after selecting a backup and confirming that its schema is compatible with the application images:

```bash
bash scripts/backup.sh restore /path/to/backup.dump --confirm-replace
```

The command stops Nginx and both application writers, restores the database in one transaction and leaves applications stopped for inspection. It replaces application data in the selected database. Verify recovery on a disposable deployment before using it against real data.

A PostgreSQL snapshot alone is not an atomic snapshot of RabbitMQ and Redis. Restoring it can replay earlier work while external webhook side effects remain committed. Review queued/in-flight work, outbox recovery and recipient deduplication during a recovery exercise.

## Rollback and certificate renewal

```bash
bash scripts/deploy.sh rollback PREVIOUS_IMAGE_TAG
```

Rollback uses cached Core, Delivery and UI images when present, or pulls missing images from the configured repository prefix. For GHCR deployments use a prior release tag recorded in `.local/deployed-image-tag` or the workflow logs and keep registry access available. Set `IMAGE_REPOSITORY_PREFIX` in `infra/.env` to the same prefix used by the workflow; empty prefixes select local image names. It changes application images, not the database, configuration files or external side effects. Check schema/configuration compatibility before rollback; startup SQL is not a general versioned migration framework.

After renewing the public certificate files, run:

```bash
bash scripts/deploy.sh renew-tls
```

This recreates Nginx so replacement file mounts are picked up. For internal gRPC certificate rotation, update the certificate/key pair together and recreate Core and Delivery; validate trust before removing the previous deployment configuration.

## Automatic GitHub deployment

[CI](../.github/workflows/ci.yml) runs secret/history scanning, Java/UI verification, deployment/security policy tests, shell/Compose validation, a live container smoke test, and dependency/container vulnerability scans. Feature-branch pushes and pull requests build, smoke-test and scan the three application images without publishing or deploying. [Deploy](../.github/workflows/deploy.yml) runs on pushes to `main` and supports manual dispatch on `main`.

```text
Push main → source/secret checks and tests → build images → Compose smoke + vulnerability scans
          → export verified image archive → load/checksum/publish to GHCR
          → production environment → verified SSH → pull images → database backup
          → Compose recreation and health gate
```

All three images are built on the x86-64 GitHub-hosted runner. Publication downloads and verifies the scanned/smoke-tested Docker image archive and pushes those same images without rebuilding. Use an x86-64 VPS; ARM hosts require changing the build platform configuration before deployment. Selective service builds/deployments are not configured: each verified release updates the three application images together. Persistent PostgreSQL, RabbitMQ and Redis volumes are retained. Compose can recreate infrastructure when its configuration changes.

### GitHub configuration

Create the `production` GitHub environment and add:

| Environment secret | Value |
| --- | --- |
| `DEPLOY_HOST` | VPS hostname or IP address |
| `DEPLOY_USER` | Linux deployment account |
| `DEPLOY_SSH_KEY` | Private key whose public key is authorized on the VPS |
| `DEPLOY_KNOWN_HOSTS` | SSH host-key entries verified independently with the VPS provider/console |

Restrict the environment to `main`. Required environment reviewers, if configured, introduce an approval step; omit that requirement for unattended deployments. Enable repository Actions and allow the workflow to publish packages. Publishing is blocked by any secret or HIGH/CRITICAL vulnerability finding. Reports are retained as `verification-reports`; review lower-severity findings there as well. Publishing uses the built-in `GITHUB_TOKEN` with `packages: write` only in the publishing job; no registry password is required in repository secrets. Existing GHCR packages must grant this repository access.

### VPS preparation

1. Prepare a clean clone at `/opt/barb-relay`, owned by the deployment user, with Git access to the repository and Docker/Compose installed. The SSH workflow does not provision the host. Docker access grants substantial host privileges.
2. Run `bash scripts/deploy.sh init`, configure real connection credentials/domain/certificates in `infra/.env`, and keep production secrets on the VPS.
3. Set `IMAGE_REPOSITORY_PREFIX=ghcr.io/<lowercase-owner>/<lowercase-repository>/` in `infra/.env`. Keep the trailing slash. Leave the VPS OTel defaults off.
4. For private GHCR packages, authenticate Docker as the deployment user on the VPS with a GitHub token that has `read:packages` and access to the packages. Public packages can be pulled anonymously. This host-side read credential is separate from the workflow's publishing token. Use `docker login ghcr.io --username YOUR_GITHUB_USER --password-stdin`; supply the token through standard input, not a committed file or command argument.
5. Commit and push these configuration files to `main`, or dispatch **Deploy** on `main` after the initial setup. Inspect the workflow and `bash scripts/deploy.sh status`.

Images are named `ghcr.io/<owner>/<repository>/barb-relay-core:sha-<full-SHA>-<run-id>-<attempt>`, with matching Delivery/UI names and tags. Workflow image names are lowercased automatically. Run/attempt suffixes prevent a rerun from replacing image tags used by an earlier release. Re-run all jobs after a publication failure so all three images have the same release tag. The workflow checks out the same revision on the VPS, passes its image prefix/tag to `deploy --pull`, and refuses a queued/re-run revision already superseded on `main`. It verifies SSH host identity, pulls all three images before restart, validates Nginx, backs up an existing database and waits for health.

Keep `IMAGE_TAG=local` as the local-build default in the template; the workflow overrides it for each release. For manual registry deployment, first check out the desired revision, then supply its full commit tag explicitly:

```bash
IMAGE_REPOSITORY_PREFIX=ghcr.io/owner/repository/ \
  IMAGE_TAG=sha-FULL_40_CHARACTER_COMMIT_SHA-RUN_ID-ATTEMPT bash scripts/deploy.sh deploy --pull
```

Deployment runs are serialized and a running deployment is not canceled by a newer push. Failed verification or incomplete image publication prevents deployment. A failed health gate can leave some new containers running: inspect the stack and choose a schema-compatible rollback explicitly. Registry tags, image availability and database/configuration compatibility remain part of rollback operations. The verified image artifact expires after one day; re-run the full workflow when it is no longer available. See [security checks](security.md#before-publishing) for scope, local commands and limitations.

No workflow, registry publication or SSH deployment is triggered by creating these files locally. The pipeline becomes active after pushing the workflows and configuring the server and GitHub environment.

Reference: [GitHub Container registry authentication](https://docs.github.com/en/packages/working-with-a-github-packages-registry/working-with-the-container-registry).

## Stopping

`bash scripts/deploy.sh stop` stops deployment containers without removing volumes. Avoid `docker compose down --volumes` on a deployment containing data you need to keep.

## Previous deployment verification

The deployment configuration was exercised locally on 11 December 2026 using isolated Compose resources, temporary credentials/certificates and loopback test ports. This was not a public VPS deployment.

- All three application images built successfully.
- Default Java verification passed: 175 tests. UI verification passed: 29 tests and the production build.
- Compose resolution, GitHub workflow validation, shell syntax and running Nginx configuration checks passed.
- HTTPS UI serving, SPA fallback, API proxying, signup, secure cookies and CSRF-protected writes passed.
- The private gRPC feed validated TLS, accepted the internal token and rejected missing credentials/invalid page sizes.
- The previous scrape pipeline successfully reached both management listeners; the current pipeline scrapes the Collector.
- A database archive was created, inspected and restored; the original business data was recovered after a controlled modification.
- One event delivered to two temporary receivers and completed both projections. Duplicate submission reused the event. The previous Jaeger pipeline showed one connected trace across both services, two webhook attempts and four outbox-processing spans.

The receiver test enabled loopback destinations only in the disposable test override; the deployment configuration keeps that policy disabled. GitHub workflows have been validated but not dispatched. Public DNS, trusted certificate issuance/renewal, host firewall, off-host backups and production capacity remain environment-specific work.

## Collector pipeline verification

Before the three-mode logging revision, on 12 December 2026, the replacement pipeline was exercised in an isolated Compose project with temporary credentials and loopback HTTPS ports:

- Both backend images built; all 175 default Java tests and all 29 UI tests passed, along with the UI production build.
- One event with two destinations produced two successful projections and one Tempo trace containing four outbox-processing spans, two webhook attempts and both completion consumers. Duplicate submission reused the event.
- Prometheus received custom outbox gauges and webhook histogram/count measurements through the Micrometer → OTel → Collector path. Automatic HTTP/JVM measurements were present; the overlapping Spring HTTP timer was absent.
- Controlled 503 responses produced failure timer observations and warning records. Loki and rotating JSON files contained matching trace IDs.
- All three provisioned Grafana data sources reported healthy; the BarbRelay dashboard was provisioned successfully.
- With all three exporters disabled, the Java agent disabled and all five monitoring containers stopped, another two-destination event completed successfully. Both services continued writing JSON files; compressed rollover archives were verified with a small test-only rollover limit. Existing file volumes survived application recreation.

These checks used disposable infrastructure; no public VPS deployment or GitHub workflow was triggered. Local logs and telemetry storage contain operational data and require their own retention and disk-capacity management.

## Three-mode verification

The three-mode revision was verified on 12 December 2026 using disposable databases, credentials and loopback test ports:

| Mode | Verified result |
| --- | --- |
| Local Docker | Both applications were console-only with the Docker `json-file` driver capped at 10 MB × three files, no application log mounts/files, two successful deliveries, and working Tempo/Loki/Prometheus export with healthy Grafana data sources. |
| Historical host-launcher verification (launchers now retired) | Both launchers started healthy host JVMs with `local-files`; console output, ECS JSON files and compressed rollover archives were verified. Two deliveries completed, with the host trace, host-instance Micrometer timer observations and application logs present in the monitoring backends. |
| Hosted VPS configuration | Agent and all exporters disabled; all five monitoring containers stopped. Both application containers remained console-only with Docker rotation and completed the two-destination scenario. |

A clean Maven verification passed all 175 default Java tests. Compose mode resolution, shell syntax, Python harness syntax, documentation links and GitHub workflow validation passed. Updated backend images built successfully. No public VPS deployment was performed; test containers and disposable volumes were removed afterward.

## CI/CD configuration verification

The deployment control flow was checked locally with actionlint, shell syntax validation, GHCR/local Compose resolution and 12 isolated deployment-script tests. Security scope/severity/coverage behavior additionally has six tests. Tests cover publication pull/preflight/backup ordering, failed pulls, failed backups, failed health checks, revision validation, preservation of the last successful release marker, local builds and rollback pulls. They do not contact GitHub, a registry or a VPS. Registry publication and SSH deployment still require the external setup described above and have not been executed.

## Pre-publication verification

CI now builds once, starts a disposable production-shaped stack for the HTTPS/UI/two-destination smoke test, scans resolved dependencies and the exact application images, and exports successful images for publication. The publishing job checks the archive checksum and pushes the loaded images; it does not rebuild them.

The local review found actionable vulnerabilities and applied compatible patches. The Spring Boot 4 / Framework 7 upgrade cleared both Spring MVC release blockers without suppressions. See the dated [security review](security.md#review-on-12-december-2026) before attempting the first hosted release. CI workflows have been linted locally but not dispatched, and no images have been published to GHCR.


## Delivery claim configuration and verification

`DELIVERY_CLAIM_LEASE_MS` defaults to 120000 and must be at least 90000. The same setting is available to script launches and the Delivery Compose service. Change it only with the maximum webhook timeout, process pauses and finalization margin in mind; it is not a throughput control. Deployment startup adds nullable claim-token/expiry columns to existing delivery tables. Drain old Delivery workers before replacing them: old workers do not understand the new claim protocol, so this change must not use a mixed-version rolling rollout.

CI runs claim, database-timeout and reconciliation regression suites against its own PostgreSQL service. To run locally, use a disposable database with DDL permissions (the schema-upgrade test removes and re-adds claim columns). Never point this suite at a running application or production database:

```bash
RELAY_DB_TEST=true RELAY_DB_URL=jdbc:postgresql://127.0.0.1:5432/claims \
RELAY_DB_USER=claims RELAY_DB_PASSWORD='<disposable database password>' \
mvn -pl barb-relay-delivery -am test -Dtest=DeliveryClaimDatabaseTest \
  -Dsurefire.failIfNoSpecifiedTests=false -Dtest.excluded.groups=none
```

See [reliability](reliability.md#attempts-and-terminal-outcomes) for claim expiry, acknowledgement ordering and duplicate HTTP behavior.


## Database connection and execution limits

Both Docker environments use the bounded database settings listed in [reliability](reliability.md#database-wait-limits). `infra/.env.example` exposes the pool size/acquisition wait, driver connection/socket waits, PostgreSQL lock/statement limits and idle-transaction limit; Compose passes them to both applications. For optional direct JVM tests, export those same variables before starting the services. These settings affect newly created application sessions, so restart each backend after changing them. The default per-instance pool is ten connections; account for both services and replica count when sizing PostgreSQL.

Local timeout/reconciliation verification uses a disposable PostgreSQL database with DDL permissions:

```bash
RELAY_DB_TEST=true RELAY_DB_URL=jdbc:postgresql://127.0.0.1:5432/claims \
RELAY_DB_USER=claims RELAY_DB_PASSWORD='<disposable database password>' \
mvn -pl barb-relay-core,barb-relay-delivery -am test \
  -Dtest=DatabaseTimeoutDatabaseTest,ReconciliationDatabaseTest,DeliveryClaimDatabaseTest \
  -Dsurefire.failIfNoSpecifiedTests=false -Dtest.excluded.groups=none
```

Reconciliation tests reset the test database's cursor and create test-only projection probes. Do not run these suites against an active application database. Database timeouts deliberately fail slow or contended operations; investigate query plans and contention before relaxing them. Schema initialization also uses the application limits, so larger future migrations need a reviewed migration procedure.

## Lifetime/cancellation upgrade

Back up the database and use a coordinated Core/Delivery upgrade; mixed old consumers cannot understand dispatch v2, completion v3 or `CANCELLED`. Drain/stop old writers before applying the new startup schema and restarting both services. The schema adds nullable/backfilled deadlines, a cancellation flag, an expiration index, Core cancellation-intent timestamps and updated status constraints. Legacy work gets a 24-hour deadline from its original creation; it can expire immediately if already older. Changing `DELIVERY_MAX_AGE_SECONDS` affects newly accepted/replayed work, not persisted deadlines. Retain Core dispatch outbox snapshots: they provide the immutable payload for cancellation before Delivery has seen the dispatch. Do not roll back to older application images without checking the new persisted states/contracts.

For a disposable acceptance stack, build all three images with the same verification tag and run `python3 scripts/container_smoke.py --tag lifecycle-verification --lifecycle`. The test uses a ten-second lifetime and controlled receivers, verifies cancellation/replay/expiration through the real API and completion pipeline, then removes only its own volumes. Your current demo data is not modified by this suite.

Local receivers started with `--network container:barb-relay-delivery-1` must be restarted after Delivery is recreated; they otherwise remain in the old container's network namespace. Keep any explicit local loopback test override in the Compose invocation only while testing.

## Delivery status snapshot upgrade

Deploy Core and Delivery together for schema-v4 intermediate progress. Stop both backends before replacing them; preserve PostgreSQL/RabbitMQ volumes and restart both with the new images. Startup SQL upgrades existing rows and creates a fresh status-feed checkpoint. Do not delete queues: the old completion route remains bound for queued v2/v3 messages and existing status-retry dead lettering. An old Core does not accept schema-v4 retry snapshots, so updating Delivery first can route them to the status DLQ. The changed protobuf field is additive, but that does not make old application validators compatible.

Run the OTel-off isolated regression after building test-tagged images:

```bash
python3 scripts/container_smoke.py --tag ci --status-updates
```

It checks the two-endpoint happy path, both intermediate retries before success/exhaustion, nonterminal gRPC repair with status publishing paused, and later duplicate handling. Test containers/volumes are disposable; existing application data is preserved. Evidence is written to `.local/security/reports/status-updates-smoke.json`.

## Emergency switches and shutdown

Production configuration stays in the host's `infra/.env`. Defaults leave registration and ingestion enabled, with five registration submissions per IP per 900 seconds. To pause either entry point, edit `REGISTRATION_ENABLED` or `INGESTION_ENABLED` to `false`, then recreate Core with the same Compose files used for that deployment:

```bash
docker compose --env-file infra/.env -f infra/compose.yml -f infra/compose.prod.yml \
  up -d --no-deps --force-recreate --wait core
```

Use `true` and repeat to resume. This is startup configuration, not a dynamic control plane. Accepted work, cancellation, login and reads continue. Replay is intentionally unaffected. Registration throttling fails closed if Redis is unavailable. For local tests, retain your explicit local override in the command rather than accidentally removing it.

Both backends use graceful HTTP shutdown, a 70-second RabbitMQ drain, 75 seconds per Spring lifecycle phase and a 180-second Docker stop grace period. Allow the full stop budget during deployment. Do not substitute `docker kill` for a graceful drain. See [shutdown behavior](reliability.md#graceful-shutdown).

## Public certificate issuance and automatic renewal

Repository support is implemented; **a real VPS/domain has not been provisioned or issued a certificate by these local checks**. Use a host-installed Certbot and its renewal timer. The Nginx port-80 ACME location serves `/.well-known/acme-challenge/` from `ACME_WEBROOT` (default `.local/acme` at the repository root) without redirecting it. Other HTTP requests redirect to HTTPS. Keep TCP 80/443 reachable for this HTTP-01 method.

On the VPS, assuming a checkout at `/opt/barb-relay`, configure the actual domain in `infra/.env`, DNS, host firewall and bootstrap TLS files first. The temporary bootstrap certificate must cover that domain; it is not a public trusted certificate. Nginx requires certificate files to exist before starting. During initial issuance use DNS-only Cloudflare records, or verify that Cloudflare rules do not redirect/intercept the challenge or require an already trusted origin certificate. After successful issuance, use Cloudflare Full (strict) when proxying HTTPS.

With Certbot installed using its official platform instructions, run these commands as the appropriate host administrator, replacing the domain and email:

```bash
sudo mkdir -p /opt/barb-relay/.local/acme
sudo chmod 755 /opt/barb-relay/.local/acme
sudo certbot certonly --webroot -w /opt/barb-relay/.local/acme \
  -d YOUR_DOMAIN --email YOUR_EMAIL --agree-tos
sudo env BARB_RELAY_ENV_FILE=/opt/barb-relay/infra/.env \
  bash /opt/barb-relay/scripts/install_tls.sh /etc/letsencrypt/live/YOUR_DOMAIN
```

The install hook checks the hostname, remaining validity and certificate/key match. It replaces the configured certificate/key files, validates Nginx configuration and recreates Nginx so file-backed secret mounts pick up the replacement inodes. It does not issue certificates or modify the internal gRPC certificate. Keep a protected copy of the previous certificate pair for manual recovery if recreation fails.

Install this root-owned, executable deploy hook at `/etc/letsencrypt/renewal-hooks/deploy/barb-relay`:

```sh
#!/bin/sh
set -eu
export BARB_RELAY_ENV_FILE=/opt/barb-relay/infra/.env
exec bash /opt/barb-relay/scripts/install_tls.sh "$RENEWED_LINEAGE"
```

Restrict it to root (`chmod 700`). Verify the renewal timer supplied by your Certbot installation is enabled (`systemctl list-timers '*certbot*'`) and run `sudo certbot renew --dry-run`. Do not install staging certificates into the live application during a dry run. Separately inspect the served live certificate's hostname/expiry after the initial installation and after an actual renewal. A host-wide hook skips certificates unrelated to BarbRelay's configured domain.

Local verification exercises the HTTP challenge path and installs a new matching self-signed certificate into a disposable Nginx container. It cannot verify public DNS, Let's Encrypt issuance, Cloudflare production routing or the VPS timer. Reference: [Certbot webroot, renewal and deploy hooks](https://eff-certbot.readthedocs.io/en/stable/using.html).

## Operational regression and retention

After building the application images with a shared tag:

```bash
python3 scripts/container_smoke.py --tag ci --operations
```

This creates a disposable stack and temporary secrets. It checks registration throttling and spoofed headers, Redis failure, both disable switches, completion of previously accepted work, in-flight graceful shutdown, actual backup/restore scripts against a second disposable PostgreSQL database, and the ACME path/certificate installation hook. It removes only its own stacks/volumes. Results are saved to `.local/security/reports/operations-smoke.json`. CI runs this alongside the live status-update smoke test.

For database cleanup use the reviewed, bounded procedure in [manual retention](retention.md). A verified dump is not an off-host disaster-recovery system: separately retain encrypted copies of required secrets and verify recovery on the actual hosting environment.

## Operational safeguard verification — 13 December 2026

Local verification passed 250 backend tests with disposable PostgreSQL, Redis, RabbitMQ and gRPC dependencies, 53 UI tests plus the production build, and 21 deployment/security/certificate-hook tests. The operational Compose check passed registration throttling (including spoofed forwarding headers and Redis outage), emergency entry-point switches, accepted-work continuation, a graceful stop during a twelve-second webhook, database archive restoration into a separate PostgreSQL stack, the ACME webroot and replacement certificate serving. Delivery stopped in 12.20 seconds with its successful attempt committed. Restoration matched counts in eight business tables across both schemas.

The initial operational verification retained the local receiver. The final publication review subsequently recreated Core, Delivery and the UI with strict public-HTTPS destination validation, removed the ignored receiver override and test receiver, and preserved existing business row counts. Telemetry remains off in that retained local deployment. The separate status-update regression also passed intermediate retries, exhaustion, gRPC repair and duplicate handling. These are local results; public certificate issuance, automatic renewal on the VPS and real Cloudflare routing remain deployment checks. No VPS was contacted and no release was pushed.

## Final release image ownership

The UI and public edge run the same package-patched Nginx image, published as `barb-relay-ui`. UI serves the static bundle; the edge mounts the reverse-proxy/TLS template and does not serve that bundle. This keeps the public edge on the same scanned artifact deployed with each release. Core, Delivery and this shared Nginx runtime remain the three published images. CI verifies the image relationship and checks strict destination/cookie/port defaults before applying isolated receiver exceptions.

## Final local review completion — 13 December 2026

The final review passed 250 backend tests, 53 UI tests and 21 script tests, plus the status/gRPC, operational/TLS and live observability Docker regressions. The patched edge serves the UI and API successfully. Java/npm dependency scans report no findings; the application images and shared edge runtime have no HIGH/CRITICAL findings. Lower-severity Ubuntu findings without listed fixes remain documented in [security](security.md#final-publication-review--13-december-2026).

The telemetry regression verifies one connected trace for each event, correlated lifecycle logs, successful retries, exhausted retries, exact finalization counts and duplicate protection. It accepts an absent cancellation series only because its controlled workload performs no cancellation; success and dead series must be present. This regression now runs in CI alongside status and operational checks.

The retained local deployment has strict public-HTTPS destination validation, telemetry off and preserved business data. Its temporary loopback override and receiver were removed. Local verification does not execute the remote GitHub workflow or provision the VPS. No commit, push, registry publication or VPS deployment was performed.
