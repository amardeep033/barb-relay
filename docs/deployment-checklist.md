# Production deployment checklist

[Deployment guide](deployment.md) · [Project overview](../README.md)

Status as of 13 December 2026. “Confirmed” refers to supplied VPS output, GitHub run screenshots or the explicit read-only check noted below; it does not claim that a new artifact deployment has run.

| Area | Status | Evidence / remaining action |
| --- | --- | --- |
| Repository push | Confirmed | Repository exists at `amardeep033/barb-relay`; earlier releases were pushed. Artifact-deployment changes still need review, commit and push by the owner. |
| Existing GitHub CI/security checks | Confirmed for the prior revision | Screenshot showed successful `verify`. New workflow, bundle tests and runtime smoke check must pass after the approved push. |
| Existing GHCR publishing | Confirmed for prior releases | Screenshot showed successful `publish`. New publishing must additionally produce the deployment bundle. |
| GHCR accessibility | Partially verified | Anonymous token/tag-list access succeeded for Core, Delivery and UI on 13 December. Verify exact digest pulls from the VPS before first deployment. |
| Production gate | Implemented; GitHub value needs verification | `ENABLE_PRODUCTION_DEPLOY` remains an explicit job condition. Set/check the repository Actions variable as `false` now; enable only after manual acceptance. |
| Production GitHub environment | Requires verification | Check/create `production`, restrict deployment branches to `main`; choose whether manual reviewers are wanted. |
| Dedicated CD SSH key | Pending | Personal `deep-vps` access works, but it is not proof of a separate deployment key. Generate a dedicated pair; authorize its public key for `amardeep`. |
| Verified SSH known hosts | Pending | Confirm server host-key fingerprint through the already trusted provider console/host. Store the independently verified entry, not blindly accepted scan output. |
| GitHub deployment secrets | Pending | Configure `DEPLOY_HOST`, `DEPLOY_USER`, `DEPLOY_SSH_KEY`, `DEPLOY_KNOWN_HOSTS` only when ready. Never paste the private key into chat. |
| VPS OS, account, SSH hardening | Confirmed from user setup/output | Ubuntu 24.04, non-root `amardeep`, SSH key access and hardening supplied. No reinstall required. |
| Docker/Compose and resources | Confirmed from VPS output | Docker 29.10.2, Compose 5.8.1, about 7.3 GiB available RAM and 45 GB free disk. Verify non-root Docker access and Python/OpenSSL/tar/flock utilities when preparing the deployment directory. |
| Firewall / ports | Confirmed from VPS output | UFW allows SSH, 80 and 443; only SSH was listening. Recheck port 80 at certificate issuance; do not expose application/database/broker/Redis ports. |
| Domain and DNS | Confirmed | `barbrelay.deep033.dev` resolves to `148.113.25.194`; Cloudflare record is DNS-only. Leave unrelated apex/www records unchanged. |
| Deployment directory | Not yet verified | Prepare `/opt/barb-relay`, owner `amardeep`, mode 0750. Do not clone the repository. If a directory already exists, inspect before changing it; preserve any environment/secrets/data. |
| Deployment bundle | Pending first new publication | Download the correct run's `production-deployment` artifact, check SHA-256, transfer over verified SSH, install into `releases/`. Installation alone starts nothing. |
| Production environment | Pending | Create host `infra/.env` mode 0600, real domain and unique PostgreSQL/RabbitMQ/Redis passwords; keep OTel disabled. Existing files are never overwritten by a release. |
| Production credentials | Pending | Run the installed release's `deploy.sh init` once. Retain signing, auth, internal and internal gRPC material. Do not regenerate keys for an existing database. |
| Encrypted off-VPS credential backup | Pending | Back up host environment and secret files separately from database archives; encrypt, copy off VPS and verify decryption/listing. Keep the encryption passphrase separately. |
| Public HTTPS certificate | Pending | Obtain a trusted certificate for `barbrelay.deep033.dev`, install the correct full chain/private key and verify hostname/expiry from the laptop without `-k`. |
| Certificate renewal | Pending | Configure Certbot webroot renewal, root-owned install hook and renewal timer. Verify ACME challenge serving, `renew --dry-run`, hook installation and actual Nginx certificate reload separately. |
| Internal gRPC certificate lifecycle | Pending | Generated during initialization; expires after one year. Record expiry and rehearse paired certificate/key rotation with Core trust. |
| Initial manual deployment | Pending | Keep the GitHub gate off; after explicit approval run the installed bundle's `deploy --pull`. Expect all seven services healthy and `current` set. |
| Production smoke acceptance | Pending | HTTPS UI, registration/login/security controls, real signed delivery, retry/terminal progression, reconciliation, OTel off and private service ports. Use a receiver you control; no loopback exception. |
| Automated CD verification | Pending | Configure secrets, enable the gate only after manual acceptance, approve a new push/dispatch, inspect the release manifest, images and health. |
| Redeployment data preservation | Verified locally; VPS verification pending | Disposable compiled-runtime regression checks two successful deliveries and persistent-volume identities across application recreation. Compare real business records/volumes before and after approved production redeployment. |
| Database backup and restoration | Verified locally; operational recovery pending | Scripts and disposable restoration checks exist. Verify a real production archive and restore into a separate disposable project/database, preserving production. Define off-VPS copy/retention and test recovery alongside retained credentials. |
| Rollback | Implemented and locally tested; VPS verification pending | Retain prior bundles and image digests. Explicit rollback selects the old configuration and images, preserves secrets/volumes and never lowers the stale-deployment guard. Review schema compatibility first. |

## Interactive order

1. On GitHub, verify `ENABLE_PRODUCTION_DEPLOY=false`.
2. On the laptop, review/approve the code changes, then commit/push explicitly.
3. Confirm new CI, publication and deployment-bundle upload; deployment must be skipped.
4. On the VPS, inspect/prepare the owned deployment directory and required runtime utilities.
5. Transfer and install the verified bundle without starting it.
6. Prepare production environment/credentials; verify an encrypted off-VPS credential backup.
7. Obtain/install HTTPS and prepare renewal, with approval before starting Nginx or the application.
8. Approve and run initial manual deployment; verify production acceptance and renewal.
9. Verify database archive restoration in an isolated target.
10. Configure dedicated CD access/GitHub secrets; only then approve enabling deployment and testing CD.

Each interactive step should identify the machine/UI, explain arguments and expected output, and wait for the owner's result. Do not repeat completed VPS/DNS setup or run remote deployment commands as part of local implementation.

## Release guarantees

- CI and publication operate on one commit; the bundle verifies matching application image revision labels and pins the published digests.
- Runner-side `main` checks, workflow serialization and a host lock/high-water mark reject stale or overlapping deployment attempts.
- Releases contain only an allowlisted runtime model, Nginx configuration, an example environment and operational scripts.
- Production secrets, environment, TLS material, PostgreSQL/RabbitMQ/Redis volumes and backups live outside versioned releases.
- Production OTel is forced off; no monitoring services or build definitions are shipped.
- Health success is required before selecting `current`. Failure reports remain failures; rollback/database recovery are explicit.
