# BarbRelay UI

[Project overview and setup](../README.md)

The public website, integration guides and web dashboard for configuring webhook applications and following deliveries from incoming requests through completed attempts.

Built with React, TypeScript, Vite, TanStack Query, React Hook Form, Zod, Tailwind CSS, and Radix UI.

## Public website

The landing page is served at `/`. Consumer documentation is available at `/docs`, with guides for setup, event submission, signature verification, delivery semantics and the API. Account access uses `/sign-in` and `/sign-up`. These public pages do not require authentication.

## Features

- Company signup, sign-in, and account management.
- Application selection and role-based workspace administration.
- API-key, event-type, endpoint, and subscription management.
- Event submission and incoming-request inspection.
- Live attempt history, retry timing, pending-delivery cancellation, and eligible replay.
- Audit-history browsing and application summaries.

## Run locally

Complete the [repository setup](../README.md#getting-started), then start the Docker Compose stack from the repository root:

```bash
docker compose --env-file infra/.env.local -f infra/compose.yml up -d --build --wait
```

Open the dashboard at **https://localhost**. This component listens on port **80** inside the private Docker network.

```bash
docker compose --env-file infra/.env.local -f infra/compose.yml logs -f ui
```

Use Compose to manage the running services. See the [deployment guide](../docs/deployment.md) for credentials, certificates and configuration.

## Tests and production build

From `barb-relay-ui/`:

```bash
npm test
npm run build
```

Vitest and React Testing Library cover frontend behavior. The production build checks TypeScript and writes the application bundle to `dist/`.

Browser tests use Playwright:

```bash
npm run test:e2e
```

Public-page browser checks run independently with `npm run test:e2e -- public.spec.ts`. Dashboard browser tests require their configured backend environment and Google Chrome at `/usr/bin/google-chrome`, or another compatible browser selected through `PLAYWRIGHT_CHROME_PATH`. See [playwright.config.ts](playwright.config.ts) for the browser and development-server configuration.

## Related components

- [Core](../barb-relay-core/README.md)
- [Delivery](../barb-relay-delivery/README.md)
- [Technical documentation](../docs/architecture.md)

## Container deployment

The module Dockerfile is built with the repository root as its context. See the [single-VPS deployment guide](../docs/deployment.md) for the complete Compose stack, TLS, credentials and operational commands.
