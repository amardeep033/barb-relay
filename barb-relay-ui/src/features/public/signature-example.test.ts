import { createHmac, timingSafeEqual } from "node:crypto";
import { Buffer } from "node:buffer";
import { runInNewContext } from "node:vm";
import { describe, expect, it } from "vitest";
import { verifySignatureExample } from "./docs-content";

const verify = runInNewContext(verifySignatureExample.replace(/^import[^\n]+\n/, "").replace("export function", "function") + "\nverifyWebhook;", { Buffer, createHmac, timingSafeEqual }) as (body: Buffer, headers: Record<string, string>, secret: string, now: number) => boolean;
const now = 1800000000;
const key = Buffer.alloc(32, 7);
const secret = "whsec_" + key.toString("base64url");
const body = Buffer.from('{ "orderId": "1042", "currency": "₹" }');
function headers(timestamp = now) {
  const delivery = "da3536a2-2bc1-47e6-9814-e866936696ad";
  return { "webhook-id": delivery, "webhook-timestamp": String(timestamp), "webhook-signature": "v1," + createHmac("sha256", key).update(delivery + "." + timestamp + ".").update(body).digest("base64") };
}
describe("published Node.js verifier", () => {
  it("accepts a valid signature over raw UTF-8 bytes", () => expect(verify(body, headers(), secret, now)).toBe(true));
  it("rejects parsed and reserialized JSON", () => expect(verify(Buffer.from(JSON.stringify(JSON.parse(body.toString()))), headers(), secret, now)).toBe(false));
  it.each([now - 301, now + 301])("rejects a correctly signed timestamp outside freshness policy: %s", timestamp => expect(verify(body, headers(timestamp), secret, now)).toBe(false));
  it("rejects malformed or absent signatures", () => {
    expect(verify(body, { ...headers(), "webhook-signature": "v1,invalid" }, secret, now)).toBe(false);
    expect(verify(body, {}, secret, now)).toBe(false);
  });
  it("rejects a modified delivery identity or wrong signing secret", () => {
    expect(verify(body, { ...headers(), "webhook-id": "another-delivery" }, secret, now)).toBe(false);
    expect(verify(body, headers(), "whsec_" + Buffer.alloc(32, 8).toString("base64url"), now)).toBe(false);
  });
});
