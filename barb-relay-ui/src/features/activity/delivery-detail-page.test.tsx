import { render, screen } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { describe, expect, it, vi } from "vitest";
import { DeliveryContent } from "./delivery-detail-page";
import { activityApi } from "./api";
import type { DeliveryDetails } from "./types";

vi.mock("@/app/layouts/workspace-layout", () => ({ useWorkspace: () => ({ app: { id: "app" } }) }));
vi.mock("./tracking-nav", () => ({ TrackingNav: () => null, TrackingNext: () => null }));
vi.mock("./cancel-button", () => ({ CancelDeliveryButton: () => <button>Cancel delivery</button> }));
vi.mock("./replay-button", () => ({ ReplayButton: () => <button>Replay</button> }));
vi.mock("./api", () => ({ activityApi: { delivery: vi.fn() } }));

function details(status: "PENDING" | "RETRY_SCHEDULED" | "DEAD"): DeliveryDetails {
  const pending = status === "PENDING";
  const at = "2026-12-13T00:00:00Z";
  return { requestBody: { test: true }, delivery: { id: "delivery", eventId: "event", endpointId: "endpoint",
    eventType: "demo", endpointUrl: "https://example.com/webhook", status, attemptCount: pending ? 0 : 1,
    maxAttempts: status === "DEAD" ? 1 : 5, httpStatus: pending ? null : 503, error: pending ? null : "HTTP 503",
    nextAttemptAt: status === "RETRY_SCHEDULED" ? "2026-12-13T00:00:30Z" : null,
    createdAt: at, updatedAt: at, replayOfId: null, replayId: null, canReplay: true, replayReason: null },
    attempts: pending ? [] : [{ attemptNumber: 1, httpStatus: 503, error: "HTTP 503", startedAt: at,
      completedAt: at, durationMs: 0, responseBody: "unavailable", contentType: "text/plain", responseTruncated: false }] };
}

function show(value: DeliveryDetails) {
  vi.mocked(activityApi.delivery).mockResolvedValue(value);
  render(<QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
    <DeliveryContent deliveryId="delivery" /></QueryClientProvider>);
}

describe("delivery progress details", () => {
  it("shows the untouched delivery budget before any HTTP attempt", async () => {
    show(details("PENDING"));
    expect(await screen.findByText("0/5")).toBeInTheDocument();
    expect(screen.getByText("Awaiting delivery")).toBeInTheDocument();
    expect(screen.queryByText("Next scheduled retry")).not.toBeInTheDocument();
  });
  it("shows committed attempt history and retry time before finalization", async () => {
    show(details("RETRY_SCHEDULED"));
    expect(await screen.findByText("1/5")).toBeInTheDocument();
    expect(screen.getByText("Retry scheduled")).toBeInTheDocument();
    expect(screen.getByText("Next scheduled retry")).toBeInTheDocument();
    expect(screen.getByText("Attempt 1")).toBeInTheDocument();
    expect(screen.getByText("unavailable")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Cancel delivery" })).toBeInTheDocument();
  });
  it("shows exhausted attempts without a next retry or cancellation action", async () => {
    show(details("DEAD"));
    expect(await screen.findByText("Attempts exhausted")).toBeInTheDocument();
    expect(screen.getByText("1/1")).toBeInTheDocument();
    expect(screen.queryByText("Next scheduled retry")).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Cancel delivery" })).not.toBeInTheDocument();
  });
});
