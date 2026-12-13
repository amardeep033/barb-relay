import { expect, test } from "@playwright/test";

test("public landing and all consumer guides work without authentication", async ({ page }) => {
  const errors: string[] = [];
  page.on("pageerror", error => errors.push(error.message));
  await page.goto("/");
  await expect(page.getByRole("heading", { level: 1 })).toContainText("Reliable webhook delivery");
  await expect(page.getByRole("link", { name: "Read the docs" })).toHaveAttribute("href", "/docs");
  await page.getByRole("link", { name: "Docs", exact: true }).click();
  await expect(page).toHaveURL(/\/docs\/getting-started$/);
  for (const section of ["applications-and-endpoints", "sending-events", "signature-verification", "delivery-semantics", "api-reference"]) {
    await page.goto("/docs/" + section);
    await expect(page.locator(".docs-article h1")).toBeVisible();
  }
  expect(errors).toEqual([]);
});

test("landing and docs fit mobile and support dark mode", async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto("/");
  await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  await page.screenshot({ path: "../.local/landing-mobile.png", fullPage: true });
  await page.getByRole("button", { name: "Switch to dark theme" }).click();
  await expect(page.getByRole("button", { name: "Switch to light theme" })).toBeVisible();
  await page.screenshot({ path: "../.local/landing-dark.png", fullPage: true });
  await page.goto("/docs/signature-verification");
  await expect(page.locator(".docs-article h1")).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  await page.screenshot({ path: "../.local/docs-mobile.png", fullPage: true });
});

test("desktop layout and explicit account routes", async ({ page }) => {
  await page.route("**/api/v1/auth/csrf", route => route.fulfill({ json: { headerName: "X-XSRF-TOKEN", token: "browser-test-token" } }));
  await page.route("**/api/v1/auth/me", route => route.fulfill({ status: 401, json: {} }));
  await page.setViewportSize({ width: 1440, height: 1000 });
  await page.goto("/");
  await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
  await page.screenshot({ path: "../.local/landing-desktop.png", fullPage: true });
  await page.getByRole("link", { name: /Sign in/ }).click();
  await expect(page.getByRole("heading", { name: "Welcome back" })).toBeVisible();
  await page.goto("/sign-up");
  await expect(page.getByRole("heading", { name: "Create your workspace" })).toBeVisible();
});
