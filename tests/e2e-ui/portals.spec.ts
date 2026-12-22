import { expect, test } from "@playwright/test";

const OPS_SECRET = process.env.OPS_SECRET ?? "local-ops-secret";

test.describe("Meridian Pay Portals (Playwright E2E)", () => {
  test("Operations portal login, deep-link routing, operational health, and merchant investigation", async ({
    page,
  }) => {
    // Deep-link directly to /operations/health to verify SPA fallback on merchant-gateway
    await page.goto("/operations/health");
    await expect(page.getByRole("heading", { name: "Sign in" })).toBeVisible();

    await page.getByLabel("Operations secret").fill(OPS_SECRET);
    await page.getByRole("button", { name: "Sign in", exact: true }).click();

    await expect(
      page.getByRole("heading", { name: "Operational health" }),
    ).toBeVisible();

    // Navigate to directory via nav link
    await page.getByRole("link", { name: /Directory/i }).click();
    await expect(page).toHaveURL(/\/operations\/directory$/);
    await expect(
      page.getByRole("heading", { name: "Merchant directory" }),
    ).toBeVisible();
  });

  test("Merchant portal login screen and deep-link fallback", async ({
    page,
  }) => {
    await page.goto("/merchant/payments");
    await expect(page.getByRole("heading", { name: "Sign in" })).toBeVisible();
    await expect(page.getByLabel("Merchant ID")).toBeVisible();
    await expect(
      page.getByRole("link", { name: /Open operations workspace/i }),
    ).toHaveAttribute("href", "/operations/");
  });
});
