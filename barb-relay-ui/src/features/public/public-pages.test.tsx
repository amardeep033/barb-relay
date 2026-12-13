import { beforeEach, describe, expect, it, vi } from "vitest";
import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import PublicLayout, { publicLinks } from "./public-layout";
import LandingPage from "./landing-page";
import DocsPage from "./docs-page";
import { sendEventExample } from "./docs-content";

function open(path = "/") {
  return render(<MemoryRouter initialEntries={[path]}><Routes><Route path="/" element={<PublicLayout />}><Route index element={<LandingPage />} /><Route path="docs/:section" element={<DocsPage />} /></Route></Routes></MemoryRouter>);
}
beforeEach(() => { vi.spyOn(window, "scrollTo").mockImplementation(() => {}); });
describe("public pages", () => {
  it("offers signup and consumer documentation without signing in", () => {
    open();
    expect(screen.getByRole("heading", { level: 1 })).toHaveTextContent("Reliable webhook delivery");
    expect(screen.getAllByRole("link", { name: /Get started/ }).every(link => link.getAttribute("href") === "/sign-up")).toBe(true);
    expect(screen.getByRole("link", { name: "Read the docs" })).toHaveAttribute("href", "/docs");
    expect(screen.getByRole("link", { name: /Sign in/ })).toHaveAttribute("href", "/sign-in");
    expect(screen.getByText("Circuit breakers")).toBeVisible();
    expect(screen.queryByText("Pricing")).not.toBeInTheDocument();
  });
  it("uses the supplied author links and MIT attribution", () => {
    open();
    expect(screen.getByRole("link", { name: "LinkedIn" })).toHaveAttribute("href", publicLinks.linkedin);
    expect(screen.getByRole("link", { name: "Email" })).toHaveAttribute("href", "mailto:amardeep96606@gmail.com");
    expect(screen.getByRole("link", { name: "MIT License" })).toHaveAttribute("href", publicLinks.license);
    expect(screen.getByText(/© 2026 BarbRelay/)).toHaveTextContent("Amardeep Kumar");
  });
  it("provides copyable ingestion examples and correct idempotency guidance", async () => {
    const user = userEvent.setup();
    const copy = vi.spyOn(navigator.clipboard, "writeText").mockResolvedValue();
    open("/docs/sending-events");
    await user.click(screen.getByRole("button", { name: "Copy Submit an event with cURL" }));
    expect(copy).toHaveBeenCalledWith(sendEventExample);
    expect(screen.getByText("Copied")).toBeVisible();
    expect(sendEventExample).toContain('"eventType":"order.created"');
    expect(sendEventExample).toContain("X-API-Key: $API_KEY");
  });
  it("does not promise exactly-once delivery or unsupported backoff", () => {
    open("/docs/delivery-semantics");
    expect(screen.getByRole("heading", { level: 1 })).toHaveTextContent("Reliable does not mean exactly once.");
    expect(screen.getByText(/does not implement exponential backoff/)).toBeVisible();
  });
  it("handles unknown guide URLs with a recovery link", () => {
    open("/docs/missing");
    expect(screen.getByRole("heading", { level: 1, name: "Guide not found" })).toBeVisible();
    expect(screen.getByRole("link", { name: "start here" })).toHaveAttribute("href", "/docs/getting-started");
  });
});
