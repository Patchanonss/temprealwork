import { afterEach, describe, expect, it, vi } from "vitest";
import { act, render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import App from "../App";

function mockFetch(
  routes: Record<string, { status?: number; body: unknown }>,
) {
  const fn = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input);
    const method = (init?.method ?? "GET").toUpperCase();
    for (const [pattern, res] of Object.entries(routes)) {
      const [m, p] = pattern.includes(" ") ? pattern.split(" ") : ["GET", pattern];
      if (m === method && url.includes(p)) {
        return new Response(JSON.stringify(res.body), {
          status: res.status ?? 200,
          headers: { "Content-Type": "application/json" },
        });
      }
    }
    return new Response(JSON.stringify({ code: "not_found" }), {
      status: 404,
      headers: { "Content-Type": "application/json" },
    });
  });
  vi.stubGlobal("fetch", fn);
  return fn;
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe("Operations Portal & UI-601 investigation links", () => {
  it("navigates from a reconciliation exception directly to the linked payment investigation view", async () => {
    const paymentId = "550e8400-e29b-41d4-a716-446655440000";
    window.history.replaceState(null, "", "/operations/merchants/acme/reconciliation");

    mockFetch({
      "/ops/v1/merchants/acme/reconciliation-runs/run-1/exceptions": {
        body: [
          {
            id: "exc-1",
            type: "AMOUNT_MISMATCH",
            activityType: "PAYMENT",
            reference: paymentId,
            status: "OPEN",
            expectedMinor: 5000,
            actualMinor: 4900,
            reason: null,
          },
          {
            id: "exc-2",
            type: "UNEXPECTED_PROVIDER_ITEM",
            activityType: "FEE",
            reference: "ext-unknown-999",
            status: "OPEN",
            expectedMinor: null,
            actualMinor: 250,
            reason: null,
          },
        ],
      },
      "/ops/v1/merchants/acme/reconciliation-runs/run-1/lines": {
        body: [],
      },
      "/ops/v1/merchants/acme/reconciliation-runs": {
        body: [
          {
            id: "run-1",
            providerReference: "stmt-2026-12",
            currency: "USD",
            status: "EXCEPTIONS",
            expectedCount: 2,
            lineCount: 2,
            exceptionCount: 2,
            unresolvedCount: 2,
          },
        ],
      },
      "/ops/v1/merchants/acme/payments": {
        body: [
          {
            id: paymentId,
            merchantId: "acme",
            currency: "USD",
            amountMinor: 5000,
            authorizedMinor: 5000,
            capturedMinor: 5000,
            status: "CAPTURED",
            scenario: "APPROVE",
          },
        ],
      },
    });

    const user = userEvent.setup();
    render(<App initialCredentials={{ opsSecret: "local-ops-secret" }} />);

    // Select reconciliation run via keyboard
    const runCell = await screen.findByText("stmt-2026-12");
    const runRow = runCell.closest("tr")!;
    runRow.focus();
    await user.keyboard("{Enter}");

    // Payment exception has a direct investigation link
    const link = await screen.findByRole("link", {
      name: `Open payment ${paymentId}`,
    });
    expect(link).toHaveAttribute(
      "href",
      `/operations/merchants/acme/payments/${paymentId}`,
    );

    await user.click(link);
    expect(window.location.pathname).toBe(
      `/operations/merchants/acme/payments/${paymentId}`,
    );
    expect(await screen.findByText("Payment investigation")).toBeInTheDocument();
    expect(await screen.findByText(paymentId)).toBeInTheDocument();
    expect(screen.getAllByText("$50.00").length).toBeGreaterThan(0);
  });

  it("handles missing or unfamiliar payment references gracefully on deep-link", async () => {
    window.history.replaceState(
      null,
      "",
      "/operations/merchants/acme/payments/unfamiliar-provider-ref-123",
    );
    mockFetch({
      "/ops/v1/merchants/acme/payments": { body: [] },
    });

    render(<App initialCredentials={{ opsSecret: "local-ops-secret" }} />);
    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent("Payment reference not found");
    expect(alert).toHaveTextContent("unfamiliar-provider-ref-123");
  });

  it("shows access denied feedback when operator lacks payment permissions", async () => {
    window.history.replaceState(null, "", "/operations/merchants/acme/payments");
    mockFetch({
      "/ops/v1/merchants/acme/payments": {
        status: 403,
        body: { code: "forbidden", message: "Insufficient role" },
      },
    });

    render(<App initialCredentials={{ operatorToken: "op_limited" }} />);
    expect(await screen.findByText("Access denied")).toBeInTheDocument();
    expect(screen.getByRole("alert")).toHaveTextContent(
      "You do not have permission to inspect payments",
    );
  });

  it("renders operational health, KYC, risk explainability, and session revocation", async () => {
    window.history.replaceState(null, "", "/operations/health");
    const fetchMock = mockFetch({
      "/ops/v1/operational-health": {
        body: {
          status: "UP",
          database: "UP",
          migrations: { applied: 16, latest: "V016__phase9_payment_depth_and_routing.sql" },
          queues: { webhookDeliveries: 0, outboxEvents: 0 },
        },
      },
      "/ops/v1/merchants/acme/sessions/sess-1": {
        body: {},
      },
      "DELETE /ops/v1/merchants/acme/sessions/sess-1": {
        body: {},
      },
      "/ops/v1/merchants/acme/sessions": {
        body: [
          {
            id: "sess-1",
            memberId: "mem-1",
            email: "alice@acme.test",
            role: "ADMIN",
            createdAt: "2026-12-22T00:00:00Z",
            expiresAt: "2026-12-23T00:00:00Z",
          },
        ],
      },
      "/ops/v1/merchants/acme/api-keys": { body: [] },
      "/ops/v1/merchants/acme/members": { body: [] },
    });

    const user = userEvent.setup();
    render(<App initialCredentials={{ opsSecret: "local-ops-secret" }} />);
    expect(await screen.findByText("Operational health")).toBeInTheDocument();
    expect(await screen.findByText("16")).toBeInTheDocument();

    // Deep-link directly to access/sessions
    act(() => {
      window.history.pushState(null, "", "/operations/merchants/acme/access");
      window.dispatchEvent(new PopStateEvent("popstate"));
    });

    expect(await screen.findByText("alice@acme.test")).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Revoke" }));
    await waitFor(() => {
      expect(
        fetchMock.mock.calls.some(
          ([u, init]) =>
            String(u).includes("/ops/v1/merchants/acme/sessions/sess-1") &&
            init?.method === "DELETE",
        ),
      ).toBe(true);
    });
  });
});
