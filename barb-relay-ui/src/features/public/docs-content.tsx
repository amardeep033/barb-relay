import type { ReactNode } from "react";
import { Link } from "react-router-dom";
import { CodeBlock } from "./code-block";

export const sendEventExample = `BASE_URL="https://your-barb-relay.example"
APPLICATION_ID="your-application-uuid"
# Supply API_KEY from your server's environment or secret store.

curl --fail-with-body --request POST \\
  "$BASE_URL/api/v1/applications/$APPLICATION_ID/events" \\
  --header "X-API-Key: $API_KEY" \\
  --header "Content-Type: application/json" \\
  --header "Idempotency-Key: order-created-1042" \\
  --data '{"eventType":"order.created","payload":{"orderId":"1042","amount":500}}'`;

export const verifySignatureExample = `import { createHmac, timingSafeEqual } from "node:crypto";

// rawBody must be the original Buffer, before JSON parsing.
export function verifyWebhook(rawBody, headers, secret, now = Math.floor(Date.now() / 1000)) {
  const deliveryId = headers["webhook-id"];
  const timestamp = headers["webhook-timestamp"];
  const signature = headers["webhook-signature"];
  if (!Buffer.isBuffer(rawBody) || !deliveryId || !timestamp || !signature) return false;
  if (!/^\\d+$/.test(timestamp)) return false;
  const signedAt = Number(timestamp);
  // Five minutes is this receiver's freshness policy.
  if (!Number.isSafeInteger(signedAt) || Math.abs(now - signedAt) > 300) return false;
  if (!/^whsec_[A-Za-z0-9_-]+$/.test(secret)) return false;
  const key = Buffer.from(secret.slice(6), "base64url");
  if (key.length !== 32) return false;
  const match = /^v1,([A-Za-z0-9+/]{43}=)$/.exec(signature);
  if (!match) return false;
  const expected = createHmac("sha256", key)
    .update(deliveryId + "." + timestamp + ".", "utf8")
    .update(rawBody)
    .digest();
  const received = Buffer.from(match[1], "base64");
  return received.length === expected.length && timingSafeEqual(received, expected);
}`;

const envelopeExample = `{
  "id": "b2b53a3f-bd90-4df0-8fa1-d116dc7467ca",
  "type": "order.created",
  "createdAt": "2026-12-13T10:00:00Z",
  "data": { "orderId": "1042", "amount": 500 }
}`;
const deliveryQuery = `curl --fail-with-body \\
  "$BASE_URL/api/v1/applications/$APPLICATION_ID/deliveries/$DELIVERY_ID" \\
  --header "X-API-Key: $API_KEY"`;

export interface Guide { slug: string; label: string; title: string; description: string; content: ReactNode }
export const guides: Guide[] = [
  { slug: "getting-started", label: "Getting started", title: "Your first delivered event.", description: "Connect an application to an endpoint, send an event and follow its delivery.", content: <>
    <h2>1. Create your workspace</h2><p><Link to="/sign-up">Create an account</Link> with your name, company, email and password. The first account is the company administrator. You can add company users and grant application access from the workspace.</p>
    <h2>2. Set up a destination</h2><p>Create an application, then add an event type such as <code>order.created</code>. Register an endpoint and subscribe it to that event type. Use a publicly reachable HTTPS receiver on port 443.</p><p>Save the endpoint signing secret securely. Your receiver uses it to verify incoming requests; it is different from the API key used to submit events.</p>
    <h2>3. Create an API key and send an event</h2><p>In the application’s API keys page, create a key and store the full value securely when it is displayed. Keep it on your server. Use the application ID shown in the workspace.</p><CodeBlock code={sendEventExample} label="Send your first event" />
    <div className="docs-note"><strong>Accepted is not delivered.</strong><p>HTTP 202 confirms event acceptance and schedules deliveries. Inspect the Deliveries page for the receiver’s result.</p></div>
    <h2>4. Follow the delivery</h2><p>Open Deliveries to see committed attempts, HTTP results and scheduled retry times. A successful receiver returns an HTTP 2xx response. If delivery fails, inspect the attempt details before changing your receiver or replaying eligible work.</p>
    <p>Next: <Link to="/docs/signature-verification">verify webhook signatures</Link> and <Link to="/docs/delivery-semantics">understand delivery guarantees</Link>.</p>
  </> },
  { slug: "applications-and-endpoints", label: "Applications & endpoints", title: "Connect your destinations.", description: "Applications group event types, API keys and the endpoints that receive their events.", content: <>
    <h2>Create an application</h2><p>Use Applications → Create application. Choose a descriptive name and optional description. Resources and keys are scoped to that application. Company administrators manage applications and grant access to company users.</p>
    <h2>Define event types</h2><p>Use stable names such as <code>order.created</code> or <code>payment.failed</code>. Names allow letters, digits, underscores, periods and hyphens, up to 120 characters. An event type’s routing name cannot be renamed after creation.</p>
    <h2>Register an endpoint</h2><p>Add a destination URL, select the event types it should receive, and choose its delivery settings. Only public HTTPS hostnames on port 443 are supported. Local/private addresses, credentials in URLs, fragments and redirects are not supported.</p>
    <ul><li><strong>Rate limit:</strong> caps delivery traffic for that endpoint.</li><li><strong>Concurrency:</strong> bounds simultaneous requests.</li><li><strong>Timeout:</strong> bounds each webhook request.</li><li><strong>Maximum attempts:</strong> limits actual delivery attempts, including the initial one.</li></ul>
    <h2>Keep your credentials separate</h2><p>The application API key authenticates event submissions. Each endpoint’s signing secret verifies requests sent to that destination. Never include either secret in frontend code, public logs or source control.</p>
    <h2>Changes apply to new accepted work</h2><p>Accepted deliveries retain their destination, signing credential and configuration snapshots. Changing or disabling an endpoint does not rewrite deliveries that have already been accepted. Cancel eligible pending deliveries explicitly if they should stop.</p>
    <p>After rotating a signing secret, retain the previous receiver verification key while accepted work using it can still arrive.</p>
  </> },
  { slug: "sending-events", label: "Sending events", title: "One request. Every subscription.", description: "Submit JSON to your application’s event API using an application-scoped key.", content: <>
    <h2>Submit an event</h2><p>Replace the example base URL and application ID. Set <code>API_KEY</code> in your server environment. Create and activate the event type and endpoint subscriptions before sending.</p><CodeBlock code={sendEventExample} label="Submit an event with cURL" />
    <p><code>eventType</code> is a registered routing name. <code>payload</code> is required JSON. One accepted event can create a separate delivery for each subscribed endpoint.</p>
    <h2>Use idempotency keys intentionally</h2><p>Choose a stable key for one logical submission. Reuse that key with the same event type and payload when retrying an uncertain API response. Equivalent submissions return the original receipt; conflicting key reuse is rejected. Use a new key for a genuinely new event.</p>
    <h2>Understand the receipt</h2><p>HTTP 202 returns the event identity and number of deliveries created. It does not mean a receiver has acknowledged a webhook. Follow the event or delivery in the dashboard, or use the monitoring API.</p><CodeBlock code={deliveryQuery} label="Inspect a delivery" />
    <h2>Handle API failures</h2><div className="docs-table-wrap"><table><thead><tr><th>Response</th><th>What to check</th></tr></thead><tbody><tr><td>400</td><td>Request validation and required fields.</td></tr><tr><td>401 / 403</td><td>The API key, application scope and access permissions.</td></tr><tr><td>409</td><td>Conflicting reuse of an idempotency key.</td></tr><tr><td>429</td><td>Rate limiting. Wait before retrying; preserve the submission key.</td></tr><tr><td>503</td><td>Temporary unavailability or disabled ingestion. Respect Retry-After when provided.</td></tr></tbody></table></div>
    <p>Keep TLS verification enabled. For a local self-signed deployment, trust its development certificate explicitly instead of disabling verification in production clients.</p>
  </> },
  { slug: "signature-verification", label: "Verify signatures", title: "Know who sent the webhook.", description: "Verify the signed request before processing it, then protect your business logic against duplicate delivery.", content: <>
    <h2>The request your endpoint receives</h2><p>BarbRelay sends an HTTP POST with <code>Content-Type: application/json</code>. The payload is wrapped in an event envelope:</p><CodeBlock code={envelopeExample} label="Example webhook body" />
    <p>The event ID is shared across destination deliveries. The <code>webhook-id</code> header identifies the individual delivery and remains stable across automatic attempts.</p>
    <div className="docs-table-wrap"><table><thead><tr><th>Header</th><th>Purpose</th></tr></thead><tbody><tr><td><code>webhook-id</code></td><td>Stable delivery ID, also sent as Idempotency-Key.</td></tr><tr><td><code>webhook-timestamp</code></td><td>Attempt start time in Unix seconds.</td></tr><tr><td><code>webhook-signature</code></td><td>v1, followed by a standard Base64 HMAC-SHA256 digest.</td></tr><tr><td><code>X-Barb-Relay-Event-Id</code></td><td>Accepted event ID.</td></tr><tr><td><code>X-Barb-Relay-Event-Type</code></td><td>Routing name of the event.</td></tr><tr><td><code>X-Barb-Relay-Attempt</code></td><td>Current attempt number.</td></tr></tbody></table></div>
    <h2>Verify the original bytes</h2><p>Decode the endpoint’s <code>whsec_</code> secret as Base64url after removing the prefix. Sign <code>deliveryId.timestamp.</code> followed by the original request body bytes. Do not parse and reserialize the JSON before verification.</p><CodeBlock code={verifySignatureExample} label="Node.js signature verification" />
    <p>Pass Node’s lowercase request headers and the raw body Buffer to this function. In a framework, configure a raw-body handler before JSON parsing. Keep your server clock synchronized. The five-minute tolerance is an example receiver policy, not BarbRelay’s delivery lifetime.</p>
    <h2>Deduplicate before repeating side effects</h2><p>A valid signature does not prevent replay. Persist the delivery ID with your business change or durable work enqueue in one transaction. If it has already been handled, return a success response without repeating the change. Do not rely on an in-memory set for durable deduplication.</p>
    <p>Return HTTP 2xx only after safely accepting the request. Manual replay creates a new delivery ID; use event identity and your own business keys when the same event must not trigger the business operation again.</p>
  </> },
  { slug: "delivery-semantics", label: "Delivery semantics", title: "Reliable does not mean exactly once.", description: "Understand retries, deferrals, delivery lifetime and the outcomes shown in your workspace.", content: <>
    <h2>Expect at-least-once requests</h2><p>An accepted delivery may reach your endpoint more than once. A timeout can occur after your receiver completes its work. Automatic attempts retain the same delivery ID; receivers must deduplicate it durably. Deliveries for different endpoints can complete in any order. Do not depend on ordering between events.</p>
    <h2>Retries and deferrals</h2><div className="docs-table-wrap"><table><thead><tr><th>Result</th><th>Behavior</th></tr></thead><tbody><tr><td>HTTP 2xx</td><td>Delivery succeeds.</td></tr><tr><td>HTTP 408, 425, 429 or 5xx</td><td>Retryable within the accepted attempt/lifetime limits.</td></tr><tr><td>Network failure or timeout</td><td>May be retried; the receiver might already have processed the request.</td></tr><tr><td>Other HTTP failure</td><td>Permanent failure.</td></tr><tr><td>Open circuit, rate or concurrency limit</td><td>Deferred without consuming an HTTP attempt.</td></tr></tbody></table></div>
    <p>The current retry mechanism uses the configured retry-queue delay. It does not implement exponential backoff, jitter or Retry-After scheduling. A circuit breaker protects an unhealthy receiver; it does not remove the delivery’s deadline.</p>
    <h2>Read delivery status</h2><ul><li><strong>PENDING:</strong> waiting for delivery processing.</li><li><strong>RETRY_SCHEDULED:</strong> a committed attempt failed and another is scheduled.</li><li><strong>SUCCEEDED:</strong> the receiver returned HTTP 2xx.</li><li><strong>DEAD:</strong> permanent failure, exhausted attempts or expiration.</li><li><strong>CANCELLED:</strong> manually cancelled.</li></ul>
    <p>The UI polls committed status snapshots, so progress can appear shortly after an attempt finishes. It includes attempt history and the next scheduled retry when available.</p>
    <h2>Lifetime, cancellation and replay</h2><p>New deliveries have a default 24-hour lifetime, configurable by the deployment owner. Time starts at acceptance and includes retries and deferrals. Expiration does not spend an attempt. Delayed dispatch may postpone when expiration becomes visible in the dashboard.</p><p>Cancel individual or selected pending deliveries from Deliveries. Cancellation prevents future attempts but cannot undo an HTTP request already sent. Replay eligible DEAD or CANCELLED deliveries to create new delivery identities with a fresh lifetime. Original history is preserved; replay is a business operation, not a broker DLQ move.</p>
  </> },
  { slug: "api-reference", label: "API reference", title: "The application API.", description: "Use a scoped key for event ingestion, delivery monitoring and supported recovery operations.", content: <>
    <h2>Authentication</h2><p>Send the application’s API key in <code>X-API-Key</code>. Keep keys server-side and rotate or revoke them in the workspace. An invalid key is rejected even if a browser session is present.</p><p>Account and configuration APIs use authenticated dashboard cookies. Cookie-authenticated writes require a fresh masked CSRF token from <code>GET /api/v1/auth/csrf</code>, sent using its returned header name. An API key does not authorize account or endpoint configuration changes.</p>
    <h2>Event and delivery routes</h2><p>Paths below are relative to your BarbRelay origin. Replace <code>{"{appId}"}</code> and resource IDs with UUIDs. These routes accept an application API key with the appropriate access.</p><div className="docs-table-wrap"><table><thead><tr><th>Method</th><th>Path</th><th>Purpose</th></tr></thead><tbody>{[
      ["POST", "/api/v1/applications/{appId}/events", "Submit eventType and payload; requires Idempotency-Key. Returns 202."],
      ["GET", "/api/v1/applications/{appId}/events", "List events."],
      ["GET", "/api/v1/applications/{appId}/events/{eventId}", "Inspect an event and its deliveries."],
      ["GET", "/api/v1/applications/{appId}/deliveries", "List deliveries."],
      ["GET", "/api/v1/applications/{appId}/deliveries/{deliveryId}", "Read status and committed attempts."],
      ["POST", "/api/v1/applications/{appId}/deliveries/{deliveryId}/replay", "Replay eligible work; requires a new Idempotency-Key."],
      ["POST", "/api/v1/applications/{appId}/deliveries/{deliveryId}/cancel", "Request cancellation. Returns 202."],
      ["POST", "/api/v1/applications/{appId}/deliveries/cancel", "Cancel selected deliveries; JSON deliveryIds array, up to 100."],
      ["GET", "/api/v1/applications/{appId}/activity-summary", "Read application activity counts."],
    ].map(([method, path, purpose]) => <tr key={path + method}><td><code>{method}</code></td><td><code>{path}</code></td><td>{purpose}</td></tr>)}</tbody></table></div>
    <h2>Lists and errors</h2><p>Lists use zero-based <code>page</code> and bounded <code>size</code> query parameters. Supported search/filter fields vary by resource. Failed requests use HTTP status and structured problem details; inspect the response rather than assuming an accepted event has been delivered.</p>
    <h2>Next steps</h2><p><Link to="/docs/sending-events">Copy a cURL example</Link>, <Link to="/docs/signature-verification">verify your receiver</Link>, or <Link to="/sign-up">create a workspace</Link> to configure applications and endpoints.</p>
  </> },
];
