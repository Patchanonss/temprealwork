import { describe, expect, it, vi } from "vitest";
import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { isUuid, minor, money } from "../api";
import { Feedback, ModalDialog, Status, Table, Tabs } from "../ui";

describe("shared formatting & validation helpers", () => {
  it("formats minor units and validates nonnegative integers", () => {
    expect(money(1250, "USD")).toBe("$12.50");
    expect(money(undefined, "USD")).toBe("—");
    expect(minor("500")).toBe(500);
    expect(() => minor("-1")).toThrow();
    expect(() => minor("12.5")).toThrow();
    expect(isUuid("550e8400-e29b-41d4-a716-446655440000")).toBe(true);
    expect(isUuid("ext-ref-999")).toBe(false);
  });
});

describe("shared accessible UI primitives", () => {
  it("renders Table with semantic headers and keyboard selection", async () => {
    const onSelect = vi.fn();
    const user = userEvent.setup();
    render(
      <Table
        caption="Sample payments"
        rows={[{ id: "p1", label: "Order 1" }]}
        rowKey={(r) => r.id}
        onSelect={onSelect}
        columns={[{ label: "Order", render: (r) => r.label }]}
      />,
    );
    expect(screen.getByRole("region", { name: "Sample payments" })).toBeInTheDocument();
    expect(screen.getByRole("columnheader", { name: "Order" })).toHaveAttribute("scope", "col");
    const row = screen.getByText("Order 1").closest("tr")!;
    row.focus();
    await user.keyboard("{Enter}");
    expect(onSelect).toHaveBeenCalledWith({ id: "p1", label: "Order 1" });
  });

  it("supports keyboard arrow navigation in Tabs", async () => {
    const onChange = vi.fn();
    const user = userEvent.setup();
    render(
      <Tabs
        label="Sections"
        active="one"
        onChange={onChange}
        tabs={[
          { id: "one", label: "One" },
          { id: "two", label: "Two" },
        ]}
      />,
    );
    const first = screen.getByRole("tab", { name: "One" });
    first.focus();
    await user.keyboard("{ArrowRight}");
    expect(onChange).toHaveBeenCalledWith("two");
  });

  it("opens and closes native ModalDialog and renders Status/Feedback", async () => {
    const onClose = vi.fn();
    const user = userEvent.setup();
    render(
      <>
        <Status value="SCA_REQUIRED" />
        <Feedback error="Boom" message="Saved" />
        <ModalDialog open title="Journal details" onClose={onClose}>
          <p>Entry content</p>
        </ModalDialog>
      </>,
    );
    expect(screen.getByText("sca required")).toBeInTheDocument();
    expect(screen.getByRole("alert")).toHaveTextContent("Boom");
    expect(screen.getByRole("status")).toHaveTextContent("Saved");
    expect(screen.getByText("Entry content")).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Close dialog" }));
    expect(onClose).toHaveBeenCalled();
  });
});
