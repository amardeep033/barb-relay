# Security

[Project overview](../README.md) · [API](api.md)

## Workspace boundaries

Each user belongs to one company. ADMIN accounts manage company users and applications; USER accounts access explicitly assigned applications. Authorization checks live account, role, company and application access. There is no global platform-administrator bypass. Mutations protect the last company administrator.

## Dashboard authentication

Access JWTs use HttpOnly cookies and a default 15-minute lifetime. Refresh tokens are opaque cookies, stored only as hashes, and rotate on use. Reuse or logout revokes the refresh family; password changes revoke the user's refresh families. The family's maximum lifetime is 30 days by default.

Cookie-authenticated writes require a masked CSRF token. Access JWT verification remains stateless: revoking a refresh family does not immediately invalidate already issued access JWTs. Live authorization still applies on business operations.

## API keys

API keys are application-scoped, hashed for storage, and checked for revocation. An explicitly supplied invalid API key does not fall back to dashboard cookies. Key revocation affects subsequent key-authenticated requests and does not cancel accepted deliveries.

## Webhook credentials and destinations

Signing credentials are encrypted using AES-GCM with endpoint identity as additional authenticated data. Delivery decrypts them internally and generates HMAC-SHA256 request signatures. Customer APIs do not expose stored plaintext secrets after issuance.

Destination policy requires permitted HTTPS destinations and validates the addresses actually used by the HTTP connection manager. Redirects are disabled. Private and special-use destinations are blocked; the explicit loopback option is for local development only. UI receiver testing additionally requires the build-time `VITE_WEBHOOK_ALLOW_LOOPBACK=true` option, which defaults to false. It permits only literal `127.0.0.1`/`::1` HTTP(S) URLs; Core and Delivery independently enforce `WEBHOOK_ALLOW_LOOPBACK`. See the [local receiver setup](../README.md#try-a-local-webhook).

Receivers should validate the signature against exact request bytes, enforce a timestamp tolerance and deduplicate delivery IDs. Signing authenticates the payload; it does not prevent replay by itself.

## Internal services and operations

The completion feed uses an internal bearer token and deadlines. Its listener defaults to loopback; non-loopback gRPC binding requires configured TLS. Management exposes read-only health only. Metrics leave via OTLP, not an application scrape endpoint. Host launchers bind management to loopback; Compose uses an unpublished container interface. Grafana is authenticated, and telemetry receiver/query ports stay on private networks or host loopback.

Host-launcher signing, JWT and internal service keys live in ignored `.local/`. The Compose deployment mounts host-managed key files from ignored `infra/secrets/` and reads connection passwords from ignored `infra/.env`. TLS termination, secure cookie settings, ingress policy and secret management must be configured for a public deployment; see [deployment](deployment.md).

## Data exposure

Incoming-request history retains sanitized metadata rather than raw request bodies or credential headers. Accepted event payloads and bounded destination response previews are persisted as business data and can contain customer information. Retention and access policies must account for both.

Logs, traces and audit details must exclude credentials, cookies and signing secrets. IDs support diagnosis and are not authorization tokens. Avoid publishing real customer payloads or local key files in screenshots and test artifacts.

## Before publishing

CI scans publishable working-tree files, the Git staging area and all available Git history using digest-pinned Gitleaks, with matched values redacted. The index is read directly from staged Git objects, so a secret removed only from the working file is still checked. The working-tree snapshot includes tracked files (even if later ignored) and untracked non-ignored source, while excluding ignored local credentials and refusing to follow repository symlinks. Ignore rules protect filenames; they do not inspect values embedded in code. Scan results are evidence, not proof that no secret exists. Real exposed credentials must be revoked/rotated and their history handled before publishing.

Digest-pinned Trivy scans the npm lockfile including development dependencies, built Java runtime JARs (including nested libraries), and the three application images including OS packages and the bundled OTel agent. Java artifacts use Trivy rootfs mode; lockfiles use filesystem mode. The dependency gate verifies expected language coverage rather than treating an empty report as a clean scan. Third-party infrastructure/observability images, the host OS and build-only Maven/Node toolchains are outside this application-image gate and require separate maintenance.

Any secret finding, scanner failure, missing required coverage, or HIGH/CRITICAL vulnerability blocks image publication. Unfixed HIGH/CRITICAL issues also block; there are no blanket suppressions or `ignore-unfixed` flags. Lower severities remain in JSON reports for review. Databases update during scans, so later runs may identify new issues in unchanged code.

Run locally on Linux, with Docker and built backend JARs:

```bash
python3 scripts/security_scan.py install
python3 scripts/security_scan.py secrets
mvn verify
python3 scripts/security_scan.py dependencies
# Build local application images with IMAGE_TAG=ci, then:
python3 scripts/security_scan.py images --tag ci
python3 scripts/container_smoke.py --tag ci
```

Reports live in ignored `.local/security/reports/`. GitHub retains redacted JSON reports and disposable smoke-test logs as `verification-reports` for seven days. The smoke test generates temporary keys, passwords and TLS certificates, uses a unique Compose project with an automatically allocated loopback HTTPS port, and cleans up only its own containers/volumes. It validates UI/SPA serving, secure login, CSRF, duplicate submission, two webhook requests with signature headers, both completion projections and a single attempt per delivery. It does not replace cryptographic unit tests, browser coverage, load tests or a production security review.

Publishing loads the exact scanned and smoke-tested image archive, verifies its checksum, and retags/pushes those images without rebuilding. The archive is retained for one day; retry the full workflow if it has expired. No registry credentials or production secret files are included in the artifact.

References: [Gitleaks](https://github.com/gitleaks/gitleaks), [Trivy language coverage](https://trivy.dev/docs/latest/coverage/language/).

## Review on 12 December 2026

The working tree at that review was scanned with Gitleaks 8.30.1 and Trivy 0.77.0. No credentials were reported in publishable working-tree or staged files, and no private-key/environment files appeared in Git's tracked-file list. This repository has no initial commit yet, so there is no committed history to scan locally; CI and later local scans also inspect available history.

Remediation performed:

- Updated the transitive UI development dependency `ws` from 8.22.1 to 8.23.2 for [CVE-2026-140009](https://github.com/websockets/ws/security/advisories/GHSA-37g9-w4hg-h9qr).
- Updated the Nginx runtime line from 1.28 to 1.30 in the UI and edge configuration; refreshed frontend Alpine packages and backend Ubuntu packages. The old UI image reported eight CRITICAL and 91 HIGH package/advisory occurrences; its rebuilt replacement reports none.
- Upgraded the reactor from Spring Boot 3.5.16 / Spring Framework 6.2.19 to Boot 4.0.10 / Framework 7.0.11. Boot manages compatible Tomcat 11, Spring Security 7, Hibernate 7 and Jackson 3 dependencies; application imports and AMQP confirmation APIs use their current equivalents. All Spring Framework modules resolve to the same patched version.
- Migrated application JSON processing to Jackson 3 while retaining Jackson annotation packages. Regression fixtures verify that previously persisted dispatch and completion JSON remains readable, including microsecond timestamps and missing optional replay IDs.
- Retained compatible patches for RabbitMQ client, PostgreSQL JDBC, HTTP Core, gRPC, Protobuf and Guava. Protobuf runtime versions are explicitly managed alongside the generator rather than leaving an older transitive runtime selected.

| Scanned target after remediation | CRITICAL | HIGH | MEDIUM | LOW |
| --- | ---: | ---: | ---: | ---: |
| npm lockfile, including development dependencies | 0 | 0 | 0 | 0 |
| Both built backend JARs | 0 | 0 | 7 | 0 |
| Core application image | 0 | 0 | 37 | 22 |
| Delivery application image | 0 | 0 | 38 | 22 |
| UI application image | 0 | 0 | 0 | 0 |

Counts are package/advisory occurrences. The dependency and image reports overlap and must not be added together.

**The two Spring MVC release blockers are resolved by the upgrade.** Both advisories are absent from the rebuilt JAR and runtime-image scans; no scanner exceptions or suppressions were added. The CI gate still blocks any future HIGH/CRITICAL finding. The original findings were:

| Advisory | Upstream conditions and current assessment |
| --- | --- |
| [CVE-2026-47884](https://spring.io/security/cve-2026-47884/) | Requires XSLT view rendering with a broad mapping and implicit view name. Source review found no `XsltView` or MVC view-rendering controllers in BarbRelay. |
| [CVE-2026-47890](https://spring.io/security/cve-2026-47890/) | Requires server-sent view fragments containing attacker-controlled data. Source review found no SSE fragment-rendering path in BarbRelay. |

Trivy reports both as CRITICAL using its selected vulnerability data; Spring rates them MEDIUM and LOW respectively. This difference is recorded rather than overriding the scanner. Source review alone has not been used as a waiver. Upstream lists Spring 7.0.9 as the public fix and 6.2.20 as enterprise-only. The upgrade uses Framework 7.0.11, beyond that fixed public version, through the Spring Boot BOM rather than overriding MVC alone.

The lower-severity review found 34 MEDIUM and 22 LOW Ubuntu package findings per backend image with no published fix recorded by the scanner. Remaining fixable MEDIUM Java findings involve RabbitMQ client and HTTP Client (Delivery); these remain visible for follow-up. There are no HIGH/CRITICAL findings in the scanned application artifacts. Full details and fixed-version fields remain in the local JSON reports and future CI artifacts. The external Nginx/DB/broker/Redis images are outside the three application-image gate and must be assessed separately before public hosting.

## Delivery cancellation authorization

Single and bulk cancellation use the same live application access checks as replay. API-key requests remain scoped to their application; cookie-authenticated requests require CSRF protection. Core rechecks access after acquiring the application lock, and every selected delivery is resolved within that application. Only durable intent is stored in Core; private broker consumers in Delivery decide terminal state. Cancellation messages carry the already-accepted snapshot, including encrypted signing material, and must remain on private broker queues. Raw snapshots and credentials are not added to telemetry.

## Public entry-point safeguards

Core limits registration to **five POST requests per client IP per 900-second fixed window**, shared across instances through Redis. Invalid or unsuccessful submissions consume the same budget. Rejections return `429` and `Retry-After`; a Redis failure returns `503` rather than permitting unbounded account creation. Throttling runs before password hashing, request-body parsing and business writes. Users behind one NAT share a budget. This limits one source's activity; it is not a global resource quota or protection against a distributed attack.

`REGISTRATION_RATE_LIMIT_REQUESTS` and `REGISTRATION_RATE_LIMIT_WINDOW_SECONDS` configure that budget. `REGISTRATION_ENABLED=false` and `INGESTION_ENABLED=false` independently reject new registrations or new event submissions with `503`. Recreate Core after changing these startup settings. Login, reads, cancellation and processing of already accepted work remain available. Replay is a separate authenticated operation and is not disabled by the ingestion switch.

Registration uses the request's resolved remote address, never a client-supplied header directly. Nginx trusts `CF-Connecting-IP` only when its TCP peer belongs to an official Cloudflare range in [cloudflare-realip.conf](../infra/nginx/cloudflare-realip.conf). It then replaces `X-Forwarded-For` with that single resolved address and clears `Forwarded`. Direct requests cannot choose their own budget by supplying either header. Keep application ports private: Spring's forwarded-header support relies on all public traffic passing through this proxy. An additional load balancer requires an explicit trust review; do not trust all private networks automatically.

The included Cloudflare ranges were checked on 13 December 2026 against the official [IPv4](https://www.cloudflare.com/ips-v4/) and [IPv6](https://www.cloudflare.com/ips-v6/) lists. Review changes to those lists during infrastructure maintenance. Local tests verify spoofed headers from an untrusted peer; real Cloudflare routing must also be checked after VPS deployment. See [Nginx real-IP handling](https://nginx.org/en/docs/http/ngx_http_realip_module.html).

Disabled event submissions are rejected before incoming-request history insertion, so they do not create database audit/history rows. Rejected traffic remains visible in ingress access logs. This is intentional: an emergency ingestion stop must not continue consuming database writes for each submission.

## Final publication review — 13 December 2026

The final source review replaced numbered configuration notes with descriptive comments, corrected management-listener/API documentation and removed a workstation-specific editor PATH override. Production destinations remain public HTTPS only. Test receivers opt into loopback exclusively through disposable or ignored local overrides; CI now checks the unmodified release model before applying those exceptions. Application/management ports must remain private and authentication cookies secure.

The renewed scan identified fixable medium-severity RabbitMQ and HTTP-client advisories. The parent POM now selects RabbitMQ Java client **5.37.1** and Apache HttpClient **5.6.3**. The scanner suggested RabbitMQ 5.36.1, but that version is absent from Maven Central; the published 5.37.1 maintenance release includes the earlier hardening. See the upstream [RabbitMQ release](https://github.com/rabbitmq/rabbitmq-java-client/releases/tag/v5.37.1) and [Apache release](https://github.com/apache/httpcomponents-client/releases/tag/rel/v5.6.3). No advisory suppressions were added.

| Final scanned target | CRITICAL | HIGH | MEDIUM | LOW | Findings with a listed fix |
| --- | ---: | ---: | ---: | ---: | ---: |
| npm lockfile, including development dependencies | 0 | 0 | 0 | 0 | 0 |
| Both built backend JARs | 0 | 0 | 0 | 0 | 0 |
| Core application image | 0 | 0 | 48 | 22 | 0 |
| Delivery application image | 0 | 0 | 48 | 22 | 0 |
| UI application image | 0 | 0 | 0 | 0 | 0 |

The remaining application-image findings are Ubuntu base-image packages; the scanner lists no fixed versions for them. They remain visible and require maintenance as upstream updates arrive. This is a dated scan result, not a guarantee against undiscovered vulnerabilities. Earlier review tables are historical and should not be combined with this one. The edge now uses the same scanned UI image with a separate mounted Nginx proxy/TLS template. Its previous upstream-only image reported three fixable HIGH BusyBox package occurrences and one MEDIUM zlib occurrence; refreshing that tag did not remove them. Reusing the patched runtime puts both Nginx roles under the existing image scan/publication gate. External database, broker and Redis images remain outside that gate.

Gitleaks found zero credentials in the final working-tree and staged snapshots. Ignored environment files, key material, personal notes and local overrides were checked for exclusion. There is no initial commit yet, so committed-history scanning remains a CI/after-commit check. The remote GitHub workflow, SSH deployment, public certificate renewal and real Cloudflare routing still require the hosting setup; local workflow validation does not execute them.
