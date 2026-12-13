import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { describe, expect, it, vi } from "vitest";
import { DeliveriesTable } from "./deliveries-table";
import { activityApi } from "./api";
import type { Delivery } from "./types";

vi.mock("@/app/layouts/workspace-layout", () => ({ useWorkspace: () => ({ app: { id: "test-app" } }) }));
vi.mock("./tracking-context", () => ({ useTracking: () => ({ open: vi.fn(), jump: vi.fn() }) }));
vi.mock("./replay-button", () => ({ ReplayButton: () => <span>Replay available</span> }));
vi.mock("./api", () => ({ activityApi: { cancel: vi.fn() } }));

function delivery(id: string, status: Delivery["status"], cancellationRequested = false): Delivery {
  return { id, status, cancellationRequested, eventId: "event", endpointId: "endpoint", eventType: "order.created",
    endpointUrl: "https://example.com/hook", attemptCount: 0, httpStatus: null, error: null,
    createdAt: "2026-12-12T00:00:00Z", updatedAt: "2026-12-12T00:00:00Z", replayOfId: null,
    replayId: null, canReplay: status === "CANCELLED", replayReason: null };
}

describe("delivery actions", () => {
  it("bulk-selects only pending deliveries without an existing cancellation request", async () => {
    vi.mocked(activityApi.cancel).mockResolvedValue([]);
    const items = [delivery("pending", "PENDING"), delivery("requested", "PENDING", true),
      delivery("succeeded", "SUCCEEDED"), delivery("cancelled", "CANCELLED")];
    render(<QueryClientProvider client={new QueryClient()}><DeliveriesTable
      data={{ items, page: 0, size: 20, totalElements: 4, totalPages: 1 }} page={0} onPage={vi.fn()} /></QueryClientProvider>);
    expect(screen.getByRole("checkbox", { name: "Select delivery requested" })).toBeDisabled();
    expect(screen.getByRole("checkbox", { name: "Select delivery succeeded" })).toBeDisabled();
    expect(screen.getByRole("checkbox", { name: "Select delivery cancelled" })).toBeDisabled();
    expect(screen.getByText("Replay available")).toBeInTheDocument();
    fireEvent.click(screen.getByRole("checkbox", { name: "Select pending deliveries on this page" }));
    fireEvent.click(screen.getByRole("button", { name: "Cancel selected (1)" }));
    fireEvent.click(screen.getByRole("button", { name: "Confirm cancellation" }));
    await waitFor(() => expect(activityApi.cancel).toHaveBeenCalledWith("test-app", ["pending"]));
  });
});


describe("retry monitoring", () => {
  it("shows committed attempt budget, network failure and retry time while keeping cancellation available", () => {
    const item: Delivery = { ...delivery("retrying", "RETRY_SCHEDULED"), attemptCount: 2, maxAttempts: 5,
      error: "Network failure", nextAttemptAt: "2026-12-13T00:00:30Z" };
    render(<QueryClientProvider client={new QueryClient()}><DeliveriesTable
      data={{ items: [item], page: 0, size: 20, totalElements: 1, totalPages: 1 }} page={0} onPage={vi.fn()} /></QueryClientProvider>);
    expect(screen.getByText("Retry scheduled")).toBeInTheDocument();
    expect(screen.getByText("2/5")).toBeInTheDocument();
    expect(screen.getByText("Network failure")).toBeInTheDocument();
    expect(screen.getByText("Next retry")).toBeInTheDocument();
    expect(document.querySelector('time[datetime="2026-12-13T00:00:30Z"]')).not.toBeNull();
    expect(screen.getByRole("checkbox", { name: "Select delivery retrying" })).toBeEnabled();
    expect(screen.getByRole("button", { name: "Cancel" })).toBeEnabled();
  });
});
