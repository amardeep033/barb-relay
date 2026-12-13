import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { CancelDeliveryButton } from "./cancel-button";
import { activityApi } from "./api";

vi.mock("@/app/layouts/workspace-layout", () => ({ useWorkspace: () => ({ app: { id: "test-app" } }) }));
vi.mock("./api", () => ({ activityApi: { cancel: vi.fn() } }));

function show(deliveryIds: string[]) {
  const queries = new QueryClient({ defaultOptions: { mutations: { retry: false } } });
  const queued = vi.fn();
  render(<QueryClientProvider client={queries}><CancelDeliveryButton deliveryIds={deliveryIds} onQueued={queued} /></QueryClientProvider>);
  return queued;
}

describe("delivery cancellation", () => {
  beforeEach(() => vi.clearAllMocks());
  it("requires confirmation before submitting a selected batch", async () => {
    vi.mocked(activityApi.cancel).mockResolvedValue([{ deliveryId: "delivery-one", status: "CANCELLATION_REQUESTED" }]);
    const queued = show(["delivery-one", "delivery-two"]);
    fireEvent.click(screen.getByRole("button", { name: "Cancel delivery" }));
    expect(activityApi.cancel).not.toHaveBeenCalled();
    expect(screen.getByText(/already in flight cannot be undone/)).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Confirm cancellation" }));
    await waitFor(() => expect(activityApi.cancel).toHaveBeenCalledWith("test-app", ["delivery-one", "delivery-two"]));
    await waitFor(() => expect(queued).toHaveBeenCalledOnce());
  });
  it("disables cancellation without selected deliveries", () => {
    show([]);
    expect(screen.getByRole("button", { name: "Cancel delivery" })).toBeDisabled();
    expect(activityApi.cancel).not.toHaveBeenCalled();
  });
});
