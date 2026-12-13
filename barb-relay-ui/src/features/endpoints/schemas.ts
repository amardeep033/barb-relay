import { z } from "zod";
import { ApiError } from "@/lib/api/client";

const allowLoopback = import.meta.env.VITE_WEBHOOK_ALLOW_LOOPBACK === "true";

export const webhookUrlHint = allowLoopback
  ? "Public HTTPS endpoints and literal loopback URLs are allowed for local testing. Other private network addresses are not allowed."
  : "Only public HTTPS endpoints are supported. Local and private network addresses are not allowed.";

export function createWebhookUrlSchema(allowLocalTesting = false) {
  return z.string().trim().max(2048).refine((value) => {
    try {
      if (value.includes("#")) return false;
      const url = new URL(value);
      if (!url.hostname || url.username || url.password) return false;
      // Match the original authority so URL normalization cannot admit shorthand IPs.
      const literalLoopback = /^https?:\/\/(?:127\.0\.0\.1|\[::1\])(?::[1-9]\d{0,4})?(?:[/?]|$)/i.test(value);
      if (allowLocalTesting && literalLoopback) return !url.port || Number(url.port) > 0;
      if (!/^https:\/\//i.test(value)) return false;
      const hostname = url.hostname.toLowerCase().replace(/\.$/, "");
      return url.protocol === "https:" && (!url.port || url.port === "443") &&
        hostname !== "localhost" && !hostname.endsWith(".localhost") &&
        !hostname.includes(":") && !/^[\d.]+$/.test(hostname) && !/^0x[\da-f]+$/.test(hostname);
    } catch {
      return false;
    }
  }, allowLocalTesting
    ? "Enter a public HTTPS URL on port 443, or an HTTP/HTTPS literal loopback URL without credentials or a fragment."
    : "Enter a valid HTTPS URL with a hostname on port 443, without credentials or a fragment.");
}

export const webhookUrlSchema = createWebhookUrlSchema(allowLoopback);

export function webhookUrlServerError(error: unknown, urlOnly = false): string | undefined {
  if (!(error instanceof ApiError)) return undefined;
  if (error.fields.url) return error.fields.url;
  if (error.status === 400 && (urlOnly || error.message.startsWith("URL must use HTTPS"))) return error.message;
  return undefined;
}

export const endpointSchema = z.object({
  name: z.string().trim().min(1, "Enter an endpoint name.").max(120),
  url: webhookUrlSchema,
  description: z.string().max(500).optional(),
  eventTypeIds: z.array(z.string().uuid()).min(1, "Select at least one event type.").max(100),
});
export type EndpointValues = z.infer<typeof endpointSchema>;
