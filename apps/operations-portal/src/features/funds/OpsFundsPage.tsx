import { useState, type FormEvent } from "react";
import {
  date,
  minor,
  money,
  opsPath,
  short,
  useCommands,
  useResource,
} from "../../../../shared/api";
import { Link, useDocumentTitle } from "../../../../shared/router";
import {
  Code,
  Feedback,
  Field,
  Form,
  PageHeading,
  Panel,
  Status,
  Table,
  Tabs,
} from "../../../../shared/ui";
import type {
  FeeSchedule,
  ManualHold,
  Movement,
  Payment,
  ProviderRoute,
  ProviderRoutingRule,
  ReserveEntry,
  SettlementBatch,
} from "../../../../shared/types";
import type { OpsCredentials } from "../auth/OpsLoginPage";

export function OpsFundsPage({
  credentials,
  merchantId,
  currency,
}: {
  credentials: OpsCredentials;
  merchantId: string;
  currency: string;
}) {
  useDocumentTitle(`${merchantId} · Funds | Operations Portal · Meridian Pay`);
  const base = opsPath(merchantId);
  const [tab, setTab] = useState("payouts");
  const [localError, setLocalError] = useState("");
  const cmd = useCommands(credentials);

  const payouts = useResource<Movement[]>(base + "/payouts", credentials);
  const paymentList = useResource<Payment[]>(
    base + "/payments?status=CAPTURED",
    credentials,
  );
  const routes = useResource<ProviderRoute[]>(
    tab === "routing" ? base + "/provider-routes" : null,
    credentials,
  );
  const routeHistory = useResource<ProviderRoute[]>(
    tab === "routing" ? base + "/provider-routes/history" : null,
    credentials,
  );
  const routingRules = useResource<ProviderRoutingRule[]>(
    tab === "routing" ? base + "/provider-routing-rules" : null,
    credentials,
  );
  const feeSchedule = useResource<FeeSchedule>(
    tab === "policies" ? base + "/fee-schedule?currency=" + currency : null,
    credentials,
  );
  const reserves = useResource<ReserveEntry[]>(
    tab === "policies" ? base + "/reserves" : null,
    credentials,
  );
  const holds = useResource<ManualHold[]>(
    tab === "policies" ? base + "/holds" : null,
    credentials,
  );
  const batches = useResource<SettlementBatch[]>(
    tab === "policies" ? base + "/settlement-batches" : null,
    credentials,
  );

  function reloadAll() {
    payouts.reload();
    paymentList.reload();
    routes.reload();
    routeHistory.reload();
    routingRules.reload();
    feeSchedule.reload();
    reserves.reload();
    holds.reload();
    batches.reload();
  }

  async function runAction(
    path: string,
    body?: unknown,
    method = "POST",
    idempotent = false,
  ) {
    setLocalError("");
    const res = await cmd.execute(base + path, body, method, idempotent);
    if (res !== undefined) reloadAll();
    return res;
  }

  function handleForm(cb: (f: Record<string, string>) => Promise<unknown>) {
    return (e: FormEvent<HTMLFormElement>) => {
      e.preventDefault();
      const f = Object.fromEntries(new FormData(e.currentTarget).entries()) as Record<
        string,
        string
      >;
      setLocalError("");
      void cb(f).catch((err) =>
        setLocalError(err instanceof Error ? err.message : "Invalid input"),
      );
    };
  }

  return (
    <>
      <PageHeading
        title="Funds, settlements & routing"
        description={`Manage payouts, settlements, fee/reserve policies, holds, and provider routing for ${merchantId}.`}
        breadcrumbs={[
          { label: "Directory", to: "/directory" },
          {
            label: merchantId,
            to: `/merchants/${encodeURIComponent(merchantId)}/overview`,
          },
          { label: "Funds" },
        ]}
        action={
          <button
            type="button"
            className="secondary compact"
            onClick={reloadAll}
          >
            Refresh
          </button>
        }
      />
      <Feedback error={localError || cmd.error} message={cmd.message} />
      <Tabs
        label="Funds sections"
        active={tab}
        onChange={setTab}
        tabs={[
          { id: "payouts", label: "Payouts & Settlements" },
          { id: "policies", label: "Fees, Reserves & Holds" },
          { id: "routing", label: "Provider Routing" },
        ]}
      />
      {tab === "payouts" && (
        <div className="stack">
          <div className="grid two">
            <Panel title="Payout requests">
              <Feedback error={payouts.error} loading={payouts.loading} />
              <Table
                caption="Payout requests"
                rows={payouts.data ?? []}
                rowKey={(p) => p.id}
                columns={[
                  { label: "Payout", render: (p) => short(p.id) },
                  {
                    label: "Amount",
                    render: (p) => money(p.amountMinor, p.currency),
                  },
                  {
                    label: "Status",
                    render: (p) => <Status value={p.status} />,
                  },
                  {
                    label: "Actions",
                    render: (p) => (
                      <div className="button-row">
                        {(p.status === "REQUESTED"
                          ? ["approve", "reject"]
                          : p.status === "APPROVED"
                            ? ["execute", "reject"]
                            : p.status === "PENDING"
                              ? ["execute"]
                              : []
                        ).map((a) => (
                          <button
                            type="button"
                            className="secondary compact"
                            key={a}
                            onClick={() =>
                              void runAction(`/payouts/${p.id}/${a}`, {})
                            }
                          >
                            {a}
                          </button>
                        ))}
                      </div>
                    ),
                  },
                ]}
              />
            </Panel>
            <Panel title="Create settlement">
              <Form
                submit="Settle payments"
                busy={cmd.busy}
                onSubmit={handleForm(async (f) =>
                  runAction(
                    "/settlements",
                    {
                      currency,
                      paymentIds: f.ids
                        .split(",")
                        .map((v) => v.trim())
                        .filter(Boolean),
                      feeMinor: minor(f.fee),
                    },
                    "POST",
                    true,
                  ),
                )}
              >
                <Field
                  label="Payment IDs"
                  hint="Separate payment IDs with commas."
                >
                  <textarea name="ids" required />
                </Field>
                <Field label="Fee in minor units">
                  <input
                    name="fee"
                    type="number"
                    min="0"
                    defaultValue="0"
                    required
                  />
                </Field>
              </Form>
            </Panel>
          </div>
          <Panel
            title="Captured payments"
            subtitle="Inspect or copy a payment ID to include in a settlement."
          >
            <Feedback error={paymentList.error} loading={paymentList.loading} />
            <Table
              caption="Captured payments"
              rows={paymentList.data ?? []}
              rowKey={(p) => p.id}
              columns={[
                {
                  label: "Payment ID",
                  render: (p) => (
                    <div className="button-row">
                      <Link
                        to={`/merchants/${encodeURIComponent(merchantId)}/payments/${encodeURIComponent(p.id)}`}
                        className="inline-link id-text"
                      >
                        {short(p.id)}
                      </Link>
                      <Code value={p.id} />
                    </div>
                  ),
                },
                {
                  label: "Amount",
                  render: (p) => money(p.capturedMinor, p.currency),
                },
                { label: "Status", render: (p) => <Status value={p.status} /> },
              ]}
            />
          </Panel>
        </div>
      )}
      {tab === "policies" && (
        <div className="stack">
          <div className="grid two">
            <Panel
              title={`Fee schedule (${currency})`}
              subtitle={
                feeSchedule.data
                  ? `Active: ${feeSchedule.data.percentageBps} bps + ${money(feeSchedule.data.fixedMinor, currency)}`
                  : "Configure merchant pricing"
              }
            >
              <Form
                submit="Save fee schedule"
                busy={cmd.busy}
                onSubmit={handleForm(async (f) =>
                  runAction(
                    "/fee-schedule",
                    {
                      currency,
                      percentageBps: minor(f.bps),
                      fixedMinor: minor(f.fixed),
                    },
                    "PUT",
                  ),
                )}
              >
                <div className="inline-fields">
                  <Field label="Percentage (bps)">
                    <input
                      name="bps"
                      type="number"
                      min="0"
                      defaultValue={feeSchedule.data?.percentageBps ?? 250}
                      required
                    />
                  </Field>
                  <Field label="Fixed fee (minor units)">
                    <input
                      name="fixed"
                      type="number"
                      min="0"
                      defaultValue={feeSchedule.data?.fixedMinor ?? 30}
                      required
                    />
                  </Field>
                </div>
              </Form>
            </Panel>
            <Panel title="Create manual hold">
              <Form
                submit="Place hold"
                busy={cmd.busy}
                onSubmit={handleForm(async (f) =>
                  runAction("/holds", {
                    currency,
                    amountMinor: minor(f.amount),
                    reason: f.reason,
                  }),
                )}
              >
                <Field label="Amount (minor units)">
                  <input name="amount" type="number" min="1" required />
                </Field>
                <Field label="Reason">
                  <input name="reason" required placeholder="Risk review hold" />
                </Field>
              </Form>
            </Panel>
          </div>
          <div className="grid two">
            <Panel
              title="Rolling reserves"
              action={
                <button
                  type="button"
                  className="secondary compact"
                  disabled={cmd.busy}
                  onClick={() => void runAction("/reserves/release-due", {})}
                >
                  Release due reserves
                </button>
              }
            >
              <Feedback error={reserves.error} loading={reserves.loading} />
              <Table
                caption="Rolling reserves"
                rows={reserves.data ?? []}
                rowKey={(r) => r.id}
                columns={[
                  { label: "ID", render: (r) => short(r.id) },
                  {
                    label: "Amount",
                    render: (r) => money(r.amountMinor, r.currency),
                  },
                  { label: "Status", render: (r) => <Status value={r.status} /> },
                  { label: "Release at", render: (r) => date(r.releaseAt) },
                ]}
              />
            </Panel>
            <Panel title="Manual holds">
              <Feedback error={holds.error} loading={holds.loading} />
              <Table
                caption="Manual holds"
                rows={holds.data ?? []}
                rowKey={(h) => h.id}
                columns={[
                  { label: "Reason", render: (h) => h.reason },
                  {
                    label: "Amount",
                    render: (h) => money(h.amountMinor, h.currency),
                  },
                  { label: "Status", render: (h) => <Status value={h.status} /> },
                  {
                    label: "Action",
                    render: (h) =>
                      h.status === "ACTIVE" || h.status === "HELD" ? (
                        <button
                          type="button"
                          className="secondary compact"
                          disabled={cmd.busy}
                          onClick={() =>
                            void runAction(`/holds/${h.id}/release`, {})
                          }
                        >
                          Release
                        </button>
                      ) : null,
                  },
                ]}
              />
            </Panel>
          </div>
          <Panel
            title="Scheduled settlement batches"
            action={
              <button
                type="button"
                className="secondary compact"
                disabled={cmd.busy}
                onClick={() =>
                  void runAction("/settlement-batches/run", { currency })
                }
              >
                Run settlement batch
              </button>
            }
          >
            <Feedback error={batches.error} loading={batches.loading} />
            <Table
              caption="Settlement batches"
              rows={batches.data ?? []}
              rowKey={(b) => b.id}
              columns={[
                { label: "Batch", render: (b) => short(b.id) },
                {
                  label: "Total",
                  render: (b) => money(b.totalMinor, b.currency),
                },
                { label: "Fee", render: (b) => money(b.feeMinor, b.currency) },
                { label: "Status", render: (b) => <Status value={b.status} /> },
                { label: "Created", render: (b) => date(b.createdAt) },
              ]}
            />
          </Panel>
        </div>
      )}
      {tab === "routing" && (
        <div className="stack">
          <div className="grid two">
            <Panel title="Provider routes">
              <Feedback error={routes.error} loading={routes.loading} />
              <Table
                caption="Provider routes"
                rows={routes.data ?? []}
                rowKey={(r) => r.currency}
                columns={[
                  { label: "Currency", render: (r) => r.currency },
                  {
                    label: "Provider",
                    render: (r) => r.provider.replaceAll("_", " "),
                  },
                  { label: "Revision", render: (r) => r.revision },
                  { label: "Updated", render: (r) => date(r.updatedAt) },
                ]}
              />
            </Panel>
            <Panel
              title="Set provider route"
              subtitle={`Applies to newly created payments in ${currency}.`}
            >
              <Form
                submit="Save route"
                busy={cmd.busy}
                onSubmit={handleForm(async (f) =>
                  runAction(
                    "/provider-routes/" + currency,
                    { provider: f.provider },
                    "PUT",
                  ),
                )}
              >
                <Field label="Provider">
                  <select name="provider">
                    <option value="CARD_SIMULATOR">Card simulator</option>
                    <option value="BANK_SIMULATOR">Bank simulator</option>
                    <option value="WALLET_SIMULATOR">Wallet simulator</option>
                  </select>
                </Field>
              </Form>
            </Panel>
          </div>
          <div className="grid two">
            <Panel title="Routing rules (with failover)">
              <Feedback
                error={routingRules.error}
                loading={routingRules.loading}
              />
              <Table
                caption="Provider routing rules"
                rows={routingRules.data ?? []}
                rowKey={(r) => r.id}
                columns={[
                  { label: "Currency", render: (r) => r.currency },
                  {
                    label: "Range",
                    render: (r) => `${r.minAmountMinor}–${r.maxAmountMinor}`,
                  },
                  { label: "Primary", render: (r) => r.primaryProvider },
                  {
                    label: "Failover",
                    render: (r) => r.failoverProvider ?? "—",
                  },
                  { label: "Priority", render: (r) => r.priority },
                ]}
              />
            </Panel>
            <Panel title="Add routing rule">
              <Form
                submit="Create rule"
                busy={cmd.busy}
                onSubmit={handleForm(async (f) =>
                  runAction("/provider-routing-rules", {
                    currency,
                    minAmountMinor: minor(f.min),
                    maxAmountMinor: minor(f.max),
                    primaryProvider: f.primary,
                    failoverProvider: f.failover || null,
                    priority: Number(f.priority || 10),
                  }),
                )}
              >
                <div className="inline-fields">
                  <Field label="Min amount">
                    <input name="min" type="number" defaultValue="0" required />
                  </Field>
                  <Field label="Max amount">
                    <input
                      name="max"
                      type="number"
                      defaultValue="1000000"
                      required
                    />
                  </Field>
                </div>
                <div className="inline-fields">
                  <Field label="Primary provider">
                    <select name="primary">
                      <option value="CARD_SIMULATOR">CARD_SIMULATOR</option>
                      <option value="BANK_SIMULATOR">BANK_SIMULATOR</option>
                      <option value="WALLET_SIMULATOR">WALLET_SIMULATOR</option>
                    </select>
                  </Field>
                  <Field label="Failover provider">
                    <select name="failover">
                      <option value="">None</option>
                      <option value="BANK_SIMULATOR">BANK_SIMULATOR</option>
                      <option value="CARD_SIMULATOR">CARD_SIMULATOR</option>
                      <option value="WALLET_SIMULATOR">WALLET_SIMULATOR</option>
                    </select>
                  </Field>
                </div>
                <Field label="Priority">
                  <input name="priority" type="number" defaultValue="10" />
                </Field>
              </Form>
            </Panel>
          </div>
          <Panel title="Route audit history">
            <Feedback
              error={routeHistory.error}
              loading={routeHistory.loading}
            />
            <Table
              caption="Provider route history"
              rows={routeHistory.data ?? []}
              rowKey={(r) => `${r.currency}-${r.revision}`}
              columns={[
                { label: "Currency", render: (r) => r.currency },
                { label: "Provider", render: (r) => r.provider },
                { label: "Revision", render: (r) => r.revision },
                { label: "Updated", render: (r) => date(r.updatedAt) },
              ]}
            />
          </Panel>
        </div>
      )}
    </>
  );
}
