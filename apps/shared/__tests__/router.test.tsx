import { describe, expect, it } from "vitest";
import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import {
  Link,
  matchRoute,
  RouterProvider,
  useLocation,
} from "../router";

function Probe() {
  const { pathname } = useLocation();
  const detail = matchRoute("/merchants/:merchantId/payments/:paymentId", pathname);
  return (
    <div>
      <div data-testid="path">{pathname}</div>
      {detail && (
        <div data-testid="params">
          {detail.merchantId}:{detail.paymentId}
        </div>
      )}
      <Link to="/directory" active={pathname === "/directory"}>
        Directory
      </Link>
      <Link to="/merchants/acme/payments/pay-123">Inspect payment</Link>
    </div>
  );
}

describe("router", () => {
  it("matches parameterized routes and decodes segments", () => {
    expect(
      matchRoute("/merchants/:merchantId/payments/:paymentId", "/merchants/m_1/payments/p%201"),
    ).toEqual({ merchantId: "m_1", paymentId: "p 1" });
    expect(matchRoute("/payments/:id", "/payments")).toBeNull();
  });

  it("navigates via Link and updates history under base path", async () => {
    window.history.replaceState(null, "", "/operations/directory");
    const user = userEvent.setup();
    render(
      <RouterProvider base="/operations">
        <Probe />
      </RouterProvider>,
    );
    expect(screen.getByTestId("path")).toHaveTextContent("/directory");
    expect(screen.getByRole("link", { name: "Directory" })).toHaveAttribute(
      "aria-current",
      "page",
    );

    await user.click(screen.getByRole("link", { name: "Inspect payment" }));
    expect(window.location.pathname).toBe("/operations/merchants/acme/payments/pay-123");
    expect(screen.getByTestId("params")).toHaveTextContent("acme:pay-123");
  });
});
