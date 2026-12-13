import { describe, expect, it } from "vitest";
import { ApiError } from "@/lib/api/client";
import { createWebhookUrlSchema, endpointSchema, webhookUrlSchema, webhookUrlServerError } from "./schemas";
const eventTypeIds = ["c212fb6d-751a-4893-a559-a7389f68d276"];
describe("endpoint validation", () => {
  it.each([
    "file:///tmp/hook",
    "ftp://example.com/hook",
    "https://user:pass@example.com/hook",
    "https://example.com/hook#fragment",
    "http://example.com/hook",
    "https://example.com:8443/hook",
    "https://localhost/hook",
    "https://api.localhost./hook",
    "https://127.0.0.1/hook",
    "https://8.8.8.8/hook",
    "https://[::1]/hook",
    "https:example.com/hook",
  ])("rejects unsupported URL %s", (url) => {
    expect(
      endpointSchema.safeParse({ name: "Test endpoint", url, eventTypeIds })
        .success,
    ).toBe(false);
  });
  it("requires an event subscription", () => {
    expect(
      endpointSchema.safeParse({
        name: "Test endpoint",
        url: "https://example.com/hook",
        eventTypeIds: [],
      }).success,
    ).toBe(false);
  });
  it("accepts HTTPS with valid event types", () => {
    expect(
      endpointSchema.safeParse({
        name: "Test endpoint",
        url: "https://example.com/hook",
        eventTypeIds,
      }).success,
    ).toBe(true);
  });
  it("accepts explicit HTTPS port 443", () => {
    expect(webhookUrlSchema.safeParse("https://example.com:443/hook").success).toBe(true);
  });
  it("maps URL-specific backend validation errors to the field", () => {
    expect(webhookUrlServerError(new ApiError("Validation failed", 400, { url: "Invalid URL" }))).toBe("Invalid URL");
    expect(webhookUrlServerError(new ApiError("URL must use HTTPS on port 443", 400))).toBe("URL must use HTTPS on port 443");
    expect(webhookUrlServerError(new ApiError("Not authorized", 403))).toBeUndefined();
    expect(webhookUrlServerError(new ApiError("Invalid destination", 400), true)).toBe("Invalid destination");
  });
});

describe("explicit local webhook testing", () => {
  const localSchema = createWebhookUrlSchema(true);
  it.each([
    "http://127.0.0.1:19093/webhook",
    "http://[::1]:19093/retry-twice",
    "https://127.0.0.1:9443/webhook",
  ])("permits literal loopback only when enabled: %s", (url) => {
    expect(localSchema.safeParse(url).success).toBe(true);
    expect(createWebhookUrlSchema().safeParse(url).success).toBe(false);
  });
  it.each([
    "http://192.168.1.10:19093/webhook",
    "http://10.0.0.1/webhook",
    "http://169.254.169.254/latest/meta-data",
    "http://localhost:19093/webhook",
    "http://127.1:19093/webhook",
    "http://2130706433:19093/webhook",
    "http://127.0.0.1.example.com:19093/webhook",
    "http://127.0.0.1:0/webhook",
    "http://127.0.0.1:65536/webhook",
    "http://user:password@127.0.0.1:19093/webhook",
    "http://127.0.0.1:19093/webhook#fragment",
    "file://127.0.0.1/webhook",
    "http://example.com/webhook",
  ])("retains URL restrictions in local mode: %s", (url) => {
    expect(localSchema.safeParse(url).success).toBe(false);
  });
  it("retains public HTTPS destinations in local mode", () => {
    expect(localSchema.safeParse("https://example.com/webhook").success).toBe(true);
  });
});
