# API reference

[Project overview](../README.md) · [Security](security.md) · [Service contracts](contracts.md)

## Access

The local Compose API base URL is `https://localhost/api/v1`, behind Nginx. Core listens internally on port 8081; Compose does not publish that port. Dashboard requests use access/refresh cookies; cookie-authenticated writes require a fresh masked CSRF token obtained from `GET /api/v1/auth/csrf`.

Application event and supported monitoring/replay operations accept an application-scoped `X-API-Key`. An explicitly invalid API key is rejected even when a dashboard session is present. Company administrator and application-access checks apply to the appropriate routes.

This catalogue lists routes and operations. Request/response field definitions and validation are maintained in the controller DTOs linked through the [Core source](../barb-relay-core/src/main/java/com/barbrelay/core/).

## Core routes

| Area | Operation | Method and path |
| --- | --- | --- |
| Accounts | Create company and first ADMIN | `POST /api/v1/users` |
| Accounts | Get specific user; self or same-company account as ADMIN | `GET /api/v1/users/{userId}` |
| Accounts | Update own name; ADMIN may update company users | `PUT /api/v1/users/{userId}` |
| Accounts | Audited; change own password; revoke refresh tokens | `PUT /api/v1/users/{userId}/password` |
| Accounts | Audited; soft-delete account; keep one company ADMIN | `DELETE /api/v1/users/{userId}` |
| Companies | Get company name and current role | `GET /api/v1/clients/{clientId}` |
| Authentication | Create CSRF token; required before cookie-authenticated writes | `GET /api/v1/auth/csrf` |
| Authentication | Log in; set access and refresh cookies | `POST /api/v1/auth/login` |
| Authentication | List recent login attempts; supports search; last 20 | `GET /api/v1/auth/login-attempts` |
| Authentication | Get signed-in user and permissions | `GET /api/v1/auth/me` |
| Authentication | Refresh access token; rotate refresh token; 30-day maximum | `POST /api/v1/auth/refresh` |
| Authentication | Log out; revoke refresh token family | `POST /api/v1/auth/logout` |
| Company users | Admin only; Audited; create company user with role and app access | `POST /api/v1/clients/{clientId}/users` |
| Company users | Admin only; list users with app access; supports search, role filter and pagination | `GET /api/v1/clients/{clientId}/users` |
| Company users | Admin only; Audited (email/role); update name, email and role; keep one ADMIN | `PUT /api/v1/clients/{clientId}/users/{userId}` |
| Company users | Admin only; Audited; reset password; revoke refresh tokens | `PUT /api/v1/clients/{clientId}/users/{userId}/password` |
| Company users | Admin only; Audited; soft-delete user and mappings; keep one ADMIN | `DELETE /api/v1/clients/{clientId}/users/{userId}` |
| membership | Admin only; Audited; map company USER to app | `PUT /api/v1/applications/{applicationId}/members` |
| membership | Admin only; Audited; remove USER app mapping | `DELETE /api/v1/applications/{applicationId}/members/{memberId}` |
| app | Admin only; create app | `POST /api/v1/users/{userId}/applications` |
| app | List accessible apps; supports search, status/client filters and pagination | `GET /api/v1/users/{userId}/applications` |
| app | Get specific accessible app | `GET /api/v1/users/{userId}/applications/{applicationId}` |
| app | Admin only; Audited (name/activation); update name, description and active state | `PUT /api/v1/users/{userId}/applications/{applicationId}` |
| app | Admin only; soft-delete app and configuration; retain history | `DELETE /api/v1/users/{userId}/applications/{applicationId}` |
| api key (app level) | Create API key | `POST /api/v1/applications/{applicationId}/api-keys` |
| api key (app level) | List API keys; supports search, status filter and pagination | `GET /api/v1/applications/{applicationId}/api-keys` |
| api key (app level) | Get specific API key | `GET /api/v1/applications/{applicationId}/api-keys/{keyId}` |
| api key (app level) | Audited; update API key name | `PUT /api/v1/applications/{applicationId}/api-keys/{keyId}` |
| api key (app level) | Admin only; revoke API key | `DELETE /api/v1/applications/{applicationId}/api-keys/{keyId}` |
| api key (app level) | Rotate API key | `POST /api/v1/applications/{applicationId}/api-keys/{keyId}/rotate` |
| event type | Create event type; routing name cannot change | `POST /api/v1/applications/{applicationId}/event-types` |
| event type | List event types; supports search, status filter and pagination | `GET /api/v1/applications/{applicationId}/event-types` |
| event type | Get specific event type | `GET /api/v1/applications/{applicationId}/event-types/{eventTypeId}` |
| event type | Update description | `PUT /api/v1/applications/{applicationId}/event-types/{eventTypeId}` |
| event type | Admin only; Audited; activate/deactivate event type | `PUT /api/v1/applications/{applicationId}/event-types/{eventTypeId}/activation` |
| event type | Admin only; soft-delete event type; retain history | `DELETE /api/v1/applications/{applicationId}/event-types/{eventTypeId}` |
| Endpoints | Audited; create endpoint with configuration and event mappings | `POST /api/v1/applications/{applicationId}/endpoints` |
| Endpoints | List endpoints; supports search, status filter and pagination | `GET /api/v1/applications/{applicationId}/endpoints` |
| Endpoints | Get specific endpoint | `GET /api/v1/applications/{applicationId}/endpoints/{endpointId}` |
| Endpoints | Audited (name/config); update name, description, rate, concurrency, retries and timeout | `PUT /api/v1/applications/{applicationId}/endpoints/{endpointId}` |
| Endpoints | Admin only; Audited; update active state, URL and event mappings | `PUT /api/v1/applications/{applicationId}/endpoints/{endpointId}/admin` |
| Endpoints | Admin only; soft-delete endpoint; retain history | `DELETE /api/v1/applications/{applicationId}/endpoints/{endpointId}` |
| Endpoints | Audited; rotate signing secret; omit secret values from audit | `POST /api/v1/applications/{applicationId}/endpoints/{endpointId}/signing-secret/rotate` |
| incoming request | List incoming requests; supports search, result, API key, auth, HTTP filters and pagination; rejected requests cannot replay | `GET /api/v1/applications/{applicationId}/incoming-requests` |
| Events | Submit event; requires idempotency key; API key or JWT cookie + CSRF; revoked/invalid keys return 401 without JWT fallback; dashboard access remains | `POST /api/v1/applications/{applicationId}/events` |
| Events | List events; supports search, status filter and pagination | `GET /api/v1/applications/{applicationId}/events` |
| Events | Get specific event with incoming request and optional deliveries | `GET /api/v1/applications/{applicationId}/events/{eventId}?includeDeliveries=true` |
| delivery | List deliveries; supports search, status/event/endpoint filters, includeReplayed and pagination | `GET /api/v1/applications/{applicationId}/deliveries` |
| delivery | Get delivery status and committed attempts, including scheduled retries | `GET /api/v1/applications/{applicationId}/deliveries/{deliveryId}` |
| delivery | Replay failed delivery; requires idempotency key; API key or JWT cookie + CSRF; inactive resources block replay; invalid keys never fall back to JWT | `POST /api/v1/applications/{applicationId}/deliveries/{deliveryId}/replay` |
| activity | Get app-level activity counts | `GET /api/v1/applications/{applicationId}/activity-summary` |
| audit log | Admin only; list audit logs; supports search, resource/action/actor/scope filters, time sort and pagination | `GET /api/v1/clients/{clientId}/audit-logs` |

## Event acceptance

Use `POST /api/v1/applications/{applicationId}/events` with an `Idempotency-Key` and JSON event type/payload. Equivalent submissions return the original event receipt; conflicting key reuse is rejected. Acceptance schedules destination deliveries and does not mean the webhooks have completed.

## Internal completion service

Delivery exposes no customer management API. Core reads `barbrelay.completions.v1.CompletionFeed/ListCompletions` over authenticated gRPC. See [contracts](contracts.md) for cursor and cumulative status semantics.

## Operational endpoints

Each service exposes read-only `/actuator/health` on a separate management listener: Core 9081, Delivery 9082. Host launchers bind loopback; Compose keeps these private. Application Prometheus scraping is removed; metrics export through OTLP and the Collector.

## Errors and pagination

Authentication, authorization, validation, idempotency conflict, rate-limit and unavailable-dependency failures are distinct outcomes. Use response status and structured problem details; do not infer completion from submission status. Paginated lists validate bounds and apply resource-specific filters; see controller contracts for each operation.

## Delivery cancellation

- `POST /api/v1/applications/{applicationId}/deliveries/{deliveryId}/cancel`
- `POST /api/v1/applications/{applicationId}/deliveries/cancel`, body: `{"deliveryIds":["uuid", "uuid"]}` (1–100 IDs).

Both use the existing application authorization, session/CSRF or application API-key rules. The service locks/revalidates access; every selected delivery must belong to the application. Bulk intent is committed atomically; an unknown/foreign delivery aborts the request. Duplicate IDs are collapsed. Responses are HTTP 202 with `{deliveryId,status}` receipt(s): `CANCELLATION_REQUESTED` or the already-known terminal status. The request does not synchronously terminate an in-flight HTTP call. `cancellationRequested` in delivery views indicates queued intent until the authoritative result arrives. `CANCELLED` deliveries support the existing replay endpoint; replay creates a fresh delivery/lifetime. Monitoring summaries expose `cancelled` separately from failed/dead-letter counts.

## Live delivery progress

Delivery list/detail responses include `RETRY_SCHEDULED`, `attemptCount`, nullable `maxAttempts`, `httpStatus`, `error` and nullable `nextAttemptAt`. Attempt details are imported after each committed result, before terminal completion. Unknown legacy budgets remain null. Filters accept `RETRY_SCHEDULED`; summary `pending` includes both `PENDING` and `RETRY_SCHEDULED`. Both states remain cancellable. Terminal responses clear `nextAttemptAt`. Polling exposes the latest projected result and can briefly lag Delivery.

## Registration throttling and emergency switches

`POST /api/v1/users` can return `429` with a positive `Retry-After` in seconds. The default shared per-IP budget is five submissions per 15 minutes. Invalid submissions also consume it. A registration limiter outage or disabled registration returns `503` with `Retry-After`.

When ingestion is disabled, `POST /api/v1/applications/{applicationId}/events` returns `503` before ingestion or incoming-request history writes. These switches do not disable login, reads, cancellation, authenticated replay or completion processing. Apply configuration by recreating Core; see [deployment](deployment.md#emergency-switches-and-shutdown).
