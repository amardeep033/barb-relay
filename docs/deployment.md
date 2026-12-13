# Deployment

[Project overview](../README.md) · [Security](security.md) · [Reliability](reliability.md) · [Production checklist](deployment-checklist.md)

## Target and scope

Production runs on one x86-64 Linux VPS with Docker Engine, Docker Compose 2.24.4 or newer, Bash, Python 3, OpenSSL, tar, SHA-256 utilities and `flock` (util-linux). Git, application source, Dockerfiles, Java, Maven and Node are not required on the VPS. Nginx exposes HTTP/HTTPS; other services stay private. Resource limits are initial allocations, not measured hosting-capacity guarantees.

Production uses a small release bundle and published images. Local development continues to use the repository's Compose files and Dockerfiles. No workflow provisions a server, configures DNS, creates production passwords or obtains public certificates.

## Infrastructure layout

In the repository:

```text
.github/workflows/
├── ci.yml
└── deploy.yml
scripts/
├── release.py                 # Build, verify and install deployment bundles
├── deployment_common.sh       # Shared paths, Compose selection and host lock
├── deploy.sh                  # Validate, deploy, inspect and roll back
├── backup.sh
└── install_tls.sh
infra/
├── compose.yml
├── compose.prod.yml
├── compose/                   # Infrastructure definitions resolved by the runner
├── nginx/
├── observability/             # Local optional monitoring stack
└── .env.example
```

On the VPS:

```text
/opt/barb-relay/
├── incoming/                  # Transferred archives/checksums and installer
├── releases/
│   └── sha-<commit>-<run-id>-<attempt>/
│       ├── release.json
│       ├── infra/
│       │   ├── compose.runtime.json
│       │   ├── .env.example
│       │   └── nginx/
│       │       ├── barb-relay.conf
│       │       └── cloudflare-realip.conf
│       └── scripts/
│           ├── release.py
│           ├── deployment_common.sh
│           ├── deploy.sh
│           ├── backup.sh
│           └── install_tls.sh
├── current -> releases/<last-healthy-release>
├── previous -> releases/<previous-healthy-release>
├── infra/
│   ├── .env                   # Host-owned; never supplied by a release
│   └── secrets/               # Host-owned credentials and certificates
├── .local/
│   ├── acme/
│   ├── deploy.lock
│   ├── latest-deployment.json # Highest attempted workflow sequence
│   └── deployed-image-tag
└── backups/                   # Database archives; copy off-host separately
```

`release.py` resolves the base model and production overrides on the runner with environment interpolation disabled, then removes build definitions, monitoring services and their unused secrets/volumes. The result is a standalone JSON Compose model. It retains seven services, health checks, private ports, resource limits and Docker log rotation. Nginx configuration is taken from that release; relative credential paths resolve against the stable host `infra/` directory.

The bundle contains ten files including its manifest. It cannot install application source, a Git checkout, an actual environment file or private credentials. Installation verifies an exact file allowlist, archive and individual file checksums, rejects links/path traversal, and refuses to overwrite a different existing release.

## Automatic GitHub deployment

```text
Push main
└── deploy.yml
    ├── verify → ci.yml
    │   ├── Secret/history scanning, Java/UI tests and configuration validation
    │   ├── Build three application images once
    │   ├── Container flows, artifact runtime/redeployment and vulnerability checks
    │   └── Export verified image archive and reports
    ├── publish
    │   ├── Check image archive checksum and load those exact images
    │   ├── Publish release-tagged images to GHCR without rebuilding
    │   └── Package the matching deployment files and upload production-deployment
    └── deploy [ENABLE_PRODUCTION_DEPLOY == true]
        ├── Check latest main revision using GitHub API on the runner
        ├── Transfer bundle and verified installer over SSH/SCP
        ├── Check latest main again immediately before remote execution
        └── On VPS: verify → install → lock → pull → preflight → backup → up → health
```

Feature-branch pushes and pull requests run CI without publishing or deploying. The production bundle is created after successful CI from an explicit checkout of that same commit. Image labels must match its revision. Published tags use `sha-<full-SHA>-<run-id>-<attempt>`; the manifest and runtime Compose model additionally pin Core, Delivery and UI to their GHCR digests. The public edge uses the same verified UI image. These application bytes cannot change if a registry tag is later moved. Infrastructure retains the repository's existing official image tags.

### GitHub configuration

Keep the **repository Actions variable** `ENABLE_PRODUCTION_DEPLOY=false` until manual production acceptance is complete. Set it under **Settings → Secrets and variables → Actions → Variables**. An absent variable also skips the deploy job. CI, publication and bundle upload still run while it is disabled.

Create/check the `production` environment under **Settings → Environments**, restrict it to `main`, and configure these environment secrets only when the server is ready:

| Secret | Value |
| --- | --- |
| `DEPLOY_HOST` | VPS IPv4 address or hostname, e.g. `148.113.25.194` |
| `DEPLOY_USER` | Non-root deployment account, e.g. `amardeep` |
| `DEPLOY_SSH_KEY` | Dedicated CD private key; do not reuse personal or office SSH keys |
| `DEPLOY_KNOWN_HOSTS` | VPS SSH host-key entry verified against the trusted provider console/host fingerprint |

The workflow uses strict SSH host checking and batch authentication. `ssh-keyscan` alone does not authenticate a host: compare its fingerprint independently before saving its output. The matching deployment public key belongs in the deployment user's `~/.ssh/authorized_keys`; use `restrict` to disable forwarding/PTY while allowing deployment commands. Docker access is effectively host-administrative access.

Actions must be enabled and able to write packages. Publishing uses `GITHUB_TOKEN` with `packages: write`, not a personal registry password. Existing packages must grant this repository access. For private packages the VPS needs a separate Docker login with package-read permission; public packages can be pulled anonymously. Anonymous metadata access for all three BarbRelay packages was verified on 13 December 2026, but a pull from the VPS remains an acceptance check.

### Revision consistency and stale deployment protection

The same checked commit drives CI, image labels and bundle contents. Each bundle records revision, unique release tag, workflow run number/attempt, image digests and file checksums. The archive checksum is verified before transfer and again over the authenticated SSH channel on the VPS. Checksums detect corruption; trust comes from the verified workflow artifacts and SSH host identity, not from an unauthenticated checksum download.

The runner checks `main` before transfer and immediately before SSH execution, without Git on the VPS. GitHub's `production-deployment` concurrency group serializes runs and never cancels an active deployment. A host `flock` also serializes deployments, rollback, backup/restore and TLS installation, including commands run manually.

Under that lock, the host rejects a workflow run number/attempt older than the highest previously accepted attempt. The high-water mark is recorded before pulling and survives failures and explicit rollback; a failed new release does not authorize an old queued workflow. Repeating the exact same release is allowed for recovery. A deploy-only workflow retry reads the original published tag from the bundle; it does not invent a tag using the retry attempt. Do not delete/reset this state to deploy an old release: use explicit rollback instead. Keep the workflow identity/run-number sequence continuous when changing workflow files.

A push can arrive after the final API check while a deployment is already running. That active deployment is allowed to finish; the newer verified workflow subsequently deploys. These checks prevent knowingly superseded queued deployments, not future pushes or atomic coordination with GitHub branch updates.

### What a failed deployment changes

Pull failures, invalid Nginx configuration and failed database backups prevent application recreation. Failed health checks do not move `current` or record a successful release. Some new containers may nevertheless be running after a failed health gate; inspect the candidate release and choose a schema-compatible rollback explicitly. There is no automatic database restore or automatic rollback.

## First deployment

Do not clone the repository on the VPS. Prepare `/opt/barb-relay` owned by the deployment user (0750), then download the **production-deployment** artifact from the desired successful publishing run to the laptop. Do not use an older workflow's bundle when setting up a newer release. Verify/extract the outer GitHub artifact ZIP on the laptop, then verify the enclosed checksum:

```bash
sha256sum -c barb-relay-deployment.sha256
tar -xzf barb-relay-deployment.tar.gz scripts/release.py
```

Transfer the archive, checksum and extracted installer to `/opt/barb-relay/incoming/` using the already verified SSH connection. For manual installation, compare the archive's SHA-256 on both machines using that trusted channel. On the VPS, from `incoming/`, install without starting containers:

```bash
sha256sum -c barb-relay-deployment.sha256
ARCHIVE_SHA="$(sha256sum barb-relay-deployment.tar.gz | cut -d ' ' -f 1)"
python3 release.py install barb-relay-deployment.tar.gz \
  --sha256 "$ARCHIVE_SHA" --home /opt/barb-relay
```

The installer prints the exact release directory. Use that path until `current` exists. Below, `RELEASE_DIR` means that printed path, not a guessed tag:

```bash
RELEASE_DIR=/opt/barb-relay/releases/sha-FULL_COMMIT-RUN_ID-ATTEMPT
bash "$RELEASE_DIR/scripts/deploy.sh" init
```

Initialization creates the host's `infra/.env` only if absent, signing/authentication/internal keys, and a private gRPC certificate for `delivery`. It does not generate Grafana credentials for production. Existing keys/certificates remain untouched. Java credentials are readable by UID 10001 inside the containers; their host parent directory is 0700. Keep `infra/.env` and the public TLS private key mode 0600. The internal gRPC certificate lasts one year; plan and verify rotation before expiry.

Edit the host environment: set `DOMAIN_NAME=barbrelay.deep033.dev` and unique PostgreSQL, RabbitMQ and Redis passwords. Never paste passwords/private keys into a ticket, workflow log or commit. Compose reads `--env-file`; scripts do not source it as shell code. Manifest image digests are authoritative; `IMAGE_TAG`/`IMAGE_REPOSITORY_PREFIX` in the host file cannot redirect artifact deployments.

Keep the agent/exporters off and `COMPOSE_PROFILES` empty. Production bundles additionally enforce disabled exporters/agent and contain no monitoring services. Keep registration/ingestion disabled while preparing the public instance if it should not accept traffic yet.

Complete encrypted credential backup and [public TLS setup](#public-certificate-issuance-and-automatic-renewal) before starting the application. Validate configuration and perform the approved manual deployment:

```bash
bash "$RELEASE_DIR/scripts/deploy.sh" config
bash "$RELEASE_DIR/scripts/deploy.sh" deploy --pull
bash /opt/barb-relay/current/scripts/deploy.sh status
```

Deployment pulls exact application digests before changing containers, validates Nginx, backs up an existing running database, and waits up to 240 seconds for service health. Initial infrastructure images are pulled by Compose. Verify the public certificate, account access, ingestion, signed deliveries, retries, intermediate attempt projection and reconciliation with controlled receivers. No private/loopback destination exception should be retained in production.

Only after manual acceptance, configure the dedicated CD secrets and set `ENABLE_PRODUCTION_DEPLOY=true`. Verify CD with a separately approved push, then prove business data and volume identities survived. No local code edit, document update or test in this repository enables the GitHub variable.

## Networking and security

Nginx publishes only 80/443; HTTP redirects to the HTTPS domain except for ACME challenges. Database, broker, Redis, application ports, management listeners and gRPC remain private. Keep the firewall limited to SSH/HTTP/HTTPS. Docker-published ports require their own review because Docker forwarding can bypass simple UFW rules.

Nginx replaces forwarded headers and trusts only configured Cloudflare ranges. Do not expose Core directly. Core uses TLS for `delivery:9092` and an internal token. Dashboard cookies are secure and production destination validation forbids loopback/private networks. PostgreSQL's bootstrap user owns the application data; it is not a separate least-privilege application role.

Database/broker bootstrap passwords do not rotate existing volume users automatically. Rotate credentials through a reviewed procedure, never by regenerating environment values on every release.

## Configuration and observability

The [environment template](../infra/.env.example) describes host settings. Production uses `/opt/barb-relay/infra/.env`, preserved across releases. Runtime scripts resolve the selected release and stable host paths; do not copy environment/secrets into release directories.

Production bundles deliberately exclude Collector, Loki, Tempo, Prometheus and Grafana. The agent and all OTLP exporters are disabled even if host environment values request them. Console logs use Docker's `json-file` rotation: 10 MB × three files per container. Reintroducing production monitoring is a separate reviewed change.

Local Docker still uses the repository model, including optional monitoring:

```bash
# After initializing credentials and providing a local development TLS certificate:
docker compose --env-file infra/.env.local -f infra/compose.yml up -d --build --wait
```

Use [infra/local.env.example](../infra/local.env.example) as the independent local environment template. Initialize with `BARB_RELAY_ENV_FILE="$PWD/infra/.env.local" bash scripts/deploy.sh init`. A source checkout retains `deploy.sh deploy` for deliberate local builds; a production bundle accepts only `deploy --pull`. See [observability](observability.md) for local telemetry details.

## Data preservation and database backup

Production always uses Compose project `barb-relay`. Releases retain the names `barb-relay_postgres_data`, `barb-relay_rabbitmq_data` and `barb-relay_redis_data`; changing the release directory does not create a new project. Deployment never runs `down --volumes`, prunes volumes or replaces host environment/secret/TLS files. It can recreate infrastructure if its configuration changes.

```bash
bash /opt/barb-relay/current/scripts/backup.sh backup
```

Archives use PostgreSQL custom format, are inspected using `pg_restore --list`, and go to protected `/opt/barb-relay/backups/`. `BARB_RELAY_BACKUP_DIR` selects another location. Backups share the deployment lock. Copy them to encrypted off-VPS storage and define retention; this script does not schedule, expire or export them.

Restoration is destructive to the selected database and requires explicit confirmation:

```bash
bash /opt/barb-relay/current/scripts/backup.sh restore /path/to/backup.dump --confirm-replace
```

It validates the archive, stops Nginx/Core/Delivery, restores in a transaction and leaves writers stopped for compatibility checks. Verify restore in a separate disposable Compose project/database before using production data. Existing local restoration tests are evidence of script behavior, not evidence that your off-VPS recovery works.

A PostgreSQL dump is not an atomic RabbitMQ/Redis snapshot. External webhook side effects may already exist when restoring older database state; account for outbox recovery, queued work and receiver deduplication.

### Separate encrypted credential backup

Signing-key loss prevents decryption of accepted endpoint credentials. Back up `infra/.env`, signing/auth/internal keys, internal gRPC material and public TLS material separately from database archives. Do not regenerate keys when restoring an existing database.

For example, on the **laptop**, once production credentials exist and GnuPG is installed:

```bash
set -o pipefail
umask 077
mkdir -p "$HOME/barb-relay-backups"
chmod 700 "$HOME/barb-relay-backups"
CREDENTIAL_BACKUP="$HOME/barb-relay-backups/credentials-$(date -u +%Y%m%dT%H%M%SZ).tar.gz.gpg"
ssh deep-vps 'tar -C /opt/barb-relay -czf - infra/.env infra/secrets' \
  | gpg --symmetric --cipher-algo AES256 --output "$CREDENTIAL_BACKUP"
gpg --decrypt "$CREDENTIAL_BACKUP" | tar -tzf -
```

Enter a strong encryption passphrase interactively and retain it separately. The verification lists filenames, not secret contents. Keep an additional encrypted copy outside both laptop and VPS, and rehearse decryption/restoration into a protected temporary directory. Never commit the backup. Certbot account/renewal state in `/etc/letsencrypt` is separate host-managed material; plan its protected backup or reissuance procedure too.

## Rollback and certificate renewal

Retain prior release directories and their registry digests. To roll back after reviewing database/schema compatibility:

```bash
bash /opt/barb-relay/current/scripts/deploy.sh rollback sha-PREVIOUS_COMMIT-RUN_ID-ATTEMPT
```

The target's own validated scripts/configuration and pinned images are selected. Health success moves `current` and `previous`; the stale-deployment high-water mark is preserved. No secrets, database contents or external side effects are reverted. Missing images can be pulled by digest. Startup SQL is not a general migration rollback framework.

After replacing public certificate files, `bash /opt/barb-relay/current/scripts/deploy.sh renew-tls` validates Nginx and recreates its file mounts. The Certbot install hook validates hostname, remaining validity and key/certificate match first. Internal gRPC rotation requires updating its pair and restarting both backends with compatible trust.

The bundle artifact is retained for 30 days; the large verified-image archive for one day. Keep approved deployment bundles/checksums and retained images for your rollback window. An expired image artifact requires rerunning full CI before publication; never rebuild an old tag silently. Do not remove current/previous releases or high-water state during manual disk cleanup.

## Stopping

`bash /opt/barb-relay/current/scripts/deploy.sh stop` stops containers while preserving volumes. Diagnose a failed first deployment with the candidate release's script because `current` is only created after health success.

References: [Compose configuration rendering](https://docs.docker.com/reference/cli/docker/compose/config/), [GitHub workflow artifacts](https://docs.github.com/en/actions/using-workflows/storing-workflow-data-as-artifacts), [GHCR authentication](https://docs.github.com/en/packages/working-with-a-github-packages-registry/working-with-the-container-registry).

The following dated local-verification sections describe earlier repository-based deployment checks. The artifact workflow and current VPS prerequisite status above and in the [checklist](deployment-checklist.md) supersede earlier statements that CI or publication had not run.

## Artifact deployment verification — 13 December 2026

Local verification passed 36 deployment/security/TLS/release tests, actionlint, shell/Python syntax and secret scans of the publishable tree, index and history (zero findings). The release tests cover archive/file integrity, unsafe entries, image revision mismatch, stale workflow/attempt rejection, retries, host locking, failed health gates, rollback, stable backup paths and repeated initialization without credential replacement.

A disposable Docker regression used the compiled runtime model with existing local application images and explicit test-only receiver exceptions. HTTPS UI, secure cookies/CSRF, two signed webhook deliveries and both projections passed. Application recreation preserved delivery identities/status and PostgreSQL/RabbitMQ/Redis volume identities. Production defaults were checked before applying the test override; no source/build or monitoring services were present in the compiled model.

The operational regression passed registration/Redis failure behavior, switches, graceful shutdown, actual backup/restoration into an isolated PostgreSQL stack, the ACME webroot and certificate installation/recreation. These checks did not deploy to the VPS or publish a release. The new workflow must still pass on GitHub after the owner's approved commit/push. Evidence is kept locally in `.local/security/reports/artifact-runtime-smoke.json` and `operations-smoke.json`.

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

The deployment control flow was checked locally with actionlint, shell syntax validation, GHCR/local Compose resolution and 12 isolated deployment-script tests. Security scope/severity/coverage behavior additionally has six tests. Tests cover publication pull/preflight/backup ordering, failed pulls, failed backups, failed health checks, revision validation, preservation of the last successful release marker, local builds and rollback pulls. They do not contact GitHub, a registry or a VPS. At that local verification point, registry publication and SSH deployment had not been executed. The current status is recorded in the production checklist.

## Pre-publication verification

CI now builds once, starts a disposable production-shaped stack for the HTTPS/UI/two-destination smoke test, scans resolved dependencies and the exact application images, and exports successful images for publication. The publishing job checks the archive checksum and pushes the loaded images; it does not rebuild them.

The local review found actionable vulnerabilities and applied compatible patches. The Spring Boot 4 / Framework 7 upgrade cleared both Spring MVC release blockers without suppressions. See the dated [security review](security.md#review-on-12-december-2026) before attempting the first hosted release. At that pre-publication review, workflows had only been linted locally and images had not yet been published. Subsequent CI and publication succeeded; see the current checklist.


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
bash /opt/barb-relay/current/scripts/deploy.sh deploy --pull
```

Use `true` and repeat to resume. This is startup configuration, not a dynamic control plane. Accepted work, cancellation, login and reads continue. Replay is intentionally unaffected. Registration throttling fails closed if Redis is unavailable. For local tests, retain your explicit local override in the command rather than accidentally removing it.

Both backends use graceful HTTP shutdown, a 70-second RabbitMQ drain, 75 seconds per Spring lifecycle phase and a 180-second Docker stop grace period. Allow the full stop budget during deployment. Do not substitute `docker kill` for a graceful drain. See [shutdown behavior](reliability.md#graceful-shutdown).

## Public certificate issuance and automatic renewal

The public domain/DNS is configured, but certificate issuance, renewal and serving on the VPS are still pending. Use host-managed Certbot with its renewal timer; application deployments do not generate or overwrite public certificates.

The Nginx ACME location serves `/.well-known/acme-challenge/` from `/opt/barb-relay/.local/acme` without redirecting. Keep TCP 80/443 reachable and initially use Cloudflare DNS-only. After public HTTPS acceptance, enabling the proxy requires Cloudflare Full (strict) and a separate verification of origin routing.

For a **first installation only**, after installing a verified bundle and preparing its host environment/credentials, Nginx needs a temporary certificate before Certbot can use its webroot. Do not run this key-generation command if either public TLS file already exists; restore/inspect existing material instead. With `RELEASE_DIR` set to the installed release and the default credential paths:

```bash
(
set -e
test ! -e /opt/barb-relay/infra/secrets/fullchain.pem
test ! -e /opt/barb-relay/infra/secrets/privkey.pem
umask 077
openssl req -x509 -newkey rsa:2048 -nodes -days 2 \
  -subj /CN=barbrelay.deep033.dev -addext subjectAltName=DNS:barbrelay.deep033.dev \
  -keyout /opt/barb-relay/infra/secrets/privkey.pem \
  -out /opt/barb-relay/infra/secrets/fullchain.pem
mkdir -p /opt/barb-relay/.local/acme
chmod 755 /opt/barb-relay/.local/acme
)
```

The subshell stops if either file already exists. The bootstrap certificate is not publicly trusted and must not be treated as HTTPS acceptance.

After explicit approval, start **only Nginx** using the installed runtime model:

```bash
bash -c 'set -euo pipefail
  source "$1/scripts/deployment_common.sh"
  "${COMPOSE[@]}" pull nginx
  "${COMPOSE[@]}" up -d --no-deps --wait nginx
' -- "$RELEASE_DIR"
```

This uses the shared Compose arguments, not a Git checkout. `--no-deps` avoids starting the backend/database just to serve the ACME challenge. Requests to the application can return 502 until the initial application deployment is complete.

With Certbot installed according to its official platform instructions, issue and install the real certificate:

```bash
sudo certbot certonly --webroot -w /opt/barb-relay/.local/acme \
  -d barbrelay.deep033.dev --email YOUR_EMAIL --agree-tos
sudo env BARB_RELAY_ENV_FILE=/opt/barb-relay/infra/.env \
  bash "$RELEASE_DIR/scripts/install_tls.sh" /etc/letsencrypt/live/barbrelay.deep033.dev
```

The install hook checks hostname, remaining validity and key/certificate match, replaces the host files, validates Nginx and recreates its file mounts. It does not change gRPC material. Protect a previous certificate pair for manual recovery if recreation fails. Initial installation uses the candidate release path because `current` does not exist until the application passes its health gate.

After the first healthy application deployment, install this root-owned executable hook at `/etc/letsencrypt/renewal-hooks/deploy/barb-relay`:

```sh
#!/bin/sh
set -eu
export BARB_RELAY_ENV_FILE=/opt/barb-relay/infra/.env
exec bash /opt/barb-relay/current/scripts/install_tls.sh "$RENEWED_LINEAGE"
```

Use owner root and mode 0700. Verify the installation's renewal timer with `systemctl list-timers '*certbot*'`, then run `sudo certbot renew --dry-run`. The webroot method does not need to stop Nginx. A default dry run does not prove the deploy hook reloaded a certificate: test the hook separately with the currently valid lineage, then inspect the certificate served by the public endpoint. Do not install staging certificates into the live application. A host-wide hook skips certificates unrelated to BarbRelay's domain.

Local operational tests verify ACME challenge serving and replacement-certificate installation against disposable Nginx. They cannot prove Let's Encrypt issuance, public routing or the VPS renewal timer. Reference: [Certbot webroot, renewal and deploy hooks](https://eff-certbot.readthedocs.io/en/stable/using.html).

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
