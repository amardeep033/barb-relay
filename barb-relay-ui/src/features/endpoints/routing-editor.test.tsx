import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { ApiError } from "@/lib/api/client";
import type { Endpoint } from "@/types/api";
import { endpointsApi } from "./api";
import { RoutingEditor } from "./routing-editor";

vi.mock("./subscription-select", () => ({ SubscriptionSelect: () => <div /> }));
vi.mock("./api", () => ({ endpointsApi: { updateUrl: vi.fn(), subscriptions: vi.fn() } }));

const endpoint: Endpoint = {
  id: "endpoint", applicationId: "app", name: "Webhook", active: true,
  url: "https://example.com/hook", description: null, eventTypeIds: [],
  configuration: { enabled: true, rateLimitPerSecond: 10, concurrencyLimit: 4, timeoutMs: 10000, maxAttempts: 5 },
  signingSecretVersion: 1, signingSecretRotatedAt: null, createdAt: "2026-01-01T00:00:00Z",
};
function setup() {
  render(<QueryClientProvider client={new QueryClient({ defaultOptions: { mutations: { retry: false } } })}>
    <RoutingEditor endpoint={endpoint} onSaved={vi.fn()} />
  </QueryClientProvider>);
}

describe("endpoint destination editor", () => {
  it("shows the helper and prevents an invalid destination from being saved", () => {
    setup();
    const input = screen.getByLabelText("Destination URL");
    expect(input).toHaveAccessibleDescription("Only public HTTPS endpoints are supported. Local and private network addresses are not allowed.");
    fireEvent.change(input, { target: { value: "http://127.0.0.1:9090/hook" } });
    fireEvent.click(screen.getByRole("button", { name: "Save destination" }));
    expect(input).toHaveAttribute("aria-invalid", "true");
    expect(screen.getByRole("alert")).toHaveTextContent("Enter a valid HTTPS URL");
    expect(endpointsApi.updateUrl).not.toHaveBeenCalled();
  });

  it("displays a backend URL validation error beside the input and clears it on edit", async () => {
    vi.mocked(endpointsApi.updateUrl).mockRejectedValueOnce(new ApiError("Destination rejected by policy", 400));
    setup();
    const input = screen.getByLabelText("Destination URL");
    fireEvent.click(screen.getByRole("button", { name: "Save destination" }));
    await waitFor(() => expect(input).toHaveAttribute("aria-invalid", "true"));
    expect(screen.getByRole("alert")).toHaveTextContent("Destination rejected by policy");
    fireEvent.change(input, { target: { value: "https://new.example.com/hook" } });
    expect(input).toHaveAttribute("aria-invalid", "false");
  });
});
