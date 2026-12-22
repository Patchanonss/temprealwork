import { afterEach, describe, expect, it, vi } from "vitest";
import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import App from "../App";

function mockFetch(routes: Record<string, (init?: RequestInit) => unknown>) {
  const fn = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input);
    const method = (init?.method ?? "GET").toUpperCase();
    for (const [pattern, handler] of Object.entries(routes)) {
      const [m, p] = pattern.includes(" ") ? pattern.split(" ") : ["GET", pattern];
      if (m === method && url.includes(p)) {
        const result = handler(init);
        return new Response(JSON.stringify(result), {
          status: 200,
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

describe("Merchant Portal", () => {
  it("renders overview balances, extended reserves, and navigates via URL routes", async () => {
    window.history.replaceState(null, "", "/merchant/");
    mockFetch({
      "/v1/merchants/acme/balances/USD/extended": () => ({
        currency: "USD",
        pendingMinor: 2500,
        availableMinor: 10000,
        reservedMinor: 1500,
        rollingReserveMinor: 1000,
        manualHoldMinor: 500,
        netAvailableMinor: 8500,
      }),
      "/v1/merchants/acme/balances/USD": () => ({
        currency: "USD",
        pendingMinor: 2500,
        availableMinor: 10000,
        reservedMinor: 1500,
        outstandingDisputeDebtMinor: 0,
      }),
      "/v1/merchants/acme/reports/statement": () => ({
        merchantId: "acme",
        currency: "USD",
        items: [],
        totals: [],
        opening: { pendingMinor: 0, availableMinor: 0, disputeDebtMinor: 0 },
        closing: { pendingMinor: 2500, availableMinor: 10000, disputeDebtMinor: 0 },
        nextCursor: null,
      }),
      "/v1/merchants/acme/reports/activity-summary": () => ({
        merchantId: "acme",
        currency: "USD",
        byType: { CAPTURE: { count: 2, amountMinor: 12500 } },
      }),
      "/v2/merchants/acme/payments": () => ({
        items: [
          {
            id: "11111111-1111-1111-1111-111111111111",
            merchantId: "acme",
            currency: "USD",
            amountMinor: 5000,
            authorizedMinor: 5000,
            capturedMinor: 2000,
            status: "PARTIALLY_CAPTURED",
            scenario: "APPROVE",
          },
        ],
        nextCursor: null,
      }),
    });

    const user = userEvent.setup();
    render(<App initialCredentials={{ merchantId: "acme", token: "mdp_test" }} />);

    expect(await screen.findByText("$100.00")).toBeInTheDocument();
    expect(screen.getByText(/Rolling \$10\.00/)).toBeInTheDocument();

    await user.click(screen.getByRole("link", { name: /Payments/i }));
    expect(window.location.pathname).toBe("/merchant/payments");
    expect(await screen.findByText("partially captured")).toBeInTheDocument();
  });

  it("supports async statement exports and webhook delivery status filtering", async () => {
    window.history.replaceState(null, "", "/merchant/statements");
    const fetchMock = mockFetch({
      "/v1/merchants/acme/reports/statement": () => ({
        merchantId: "acme",
        currency: "USD",
        items: [],
        totals: [],
        opening: { pendingMinor: 0, availableMinor: 0, disputeDebtMinor: 0 },
        closing: { pendingMinor: 0, availableMinor: 0, disputeDebtMinor: 0 },
        nextCursor: null,
      }),
      "POST /v1/merchants/acme/reports/exports": () => ({
        jobId: "job-42",
        merchantId: "acme",
        currency: "USD",
        status: "COMPLETED",
        rowCount: 12,
      }),
      "/v1/merchants/acme/reports/exports/job-42": () => ({
        jobId: "job-42",
        merchantId: "acme",
        currency: "USD",
        status: "COMPLETED",
        rowCount: 12,
      }),
      "/v1/merchants/acme/webhook-subscriptions/sub-1/deliveries": () => [
        {
          id: "del-1",
          eventId: "evt-1",
          eventType: "payment.captured",
          status: "DEAD",
          attemptCount: 3,
          lastStatusCode: 500,
          lastError: "timeout",
          createdAt: "2026-12-22T00:00:00Z",
        },
      ],
      "/v1/merchants/acme/webhook-subscriptions": () => [
        {
          id: "sub-1",
          name: "Primary",
          url: "http://127.0.0.1:8084/simulator/webhooks/acme/success",
          eventTypes: ["payment.captured"],
          active: true,
        },
      ],
    });

    const user = userEvent.setup();
    render(<App initialCredentials={{ merchantId: "acme", token: "mdp_test" }} />);

    await user.click(await screen.findByRole("button", { name: "Start async export" }));
    expect(await screen.findByRole("button", { name: "Download export CSV" })).toBeInTheDocument();

    await user.click(screen.getByRole("link", { name: /Webhooks/i }));
    await user.click(await screen.findByText("Primary"));
    await user.selectOptions(screen.getByLabelText("Filter delivery status"), "DEAD");

    await waitFor(() => {
      expect(
        fetchMock.mock.calls.some(([u]) =>
          String(u).includes("/webhook-subscriptions/sub-1/deliveries?status=DEAD"),
        ),
      ).toBe(true);
    });
  });
});
