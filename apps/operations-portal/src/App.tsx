import { useState, type FormEvent } from "react";
import {
  request,
  useResource,
  useCommands,
  opsPath,
  money,
  short,
  date,
  query,
  type Credentials,
} from "../../shared/api";
import {
  Shell,
  LoginLayout,
  PageHeading,
  Panel,
  Metric,
  Status,
  Table,
  Form,
  Field,
  Feedback,
  Code,
  CurrencySelect,
} from "../../shared/ui";
import type {
  Merchant,
  Dashboard,
  RiskAssessment,
  Movement,
  Dispute,
  ReconciliationRun,
  ReconciliationException,
  Payment,
} from "../../shared/types";

const nav = [
  { id: "directory", label: "Directory", icon: "◫" },
  { id: "overview", label: "Overview", icon: "◈" },
  { id: "risk", label: "Risk review", icon: "◇" },
  { id: "funds", label: "Funds", icon: "↔" },
  { id: "disputes", label: "Disputes", icon: "◎" },
  { id: "reconciliation", label: "Reconciliation", icon: "≋" },
  { id: "access", label: "Access", icon: "♙" },
];
function values(e: FormEvent<HTMLFormElement>) {
  e.preventDefault();
  return Object.fromEntries(new FormData(e.currentTarget).entries()) as Record<
    string,
    string
  >;
}
function amount(value: string) {
  const n = Number(value);
  if (!Number.isSafeInteger(n) || n < 0 || value.trim() === "")
    throw new Error("Enter a nonnegative integer amount.");
  return n;
}
export default function App() {
  const [secret, setSecret] = useState("");
  const [input, setInput] = useState("");
  const [error, setError] = useState("");
  const [merchant, setMerchant] = useState("");
  const [page, setPage] = useState("directory");
  const [currency, setCurrency] = useState("USD");
  async function login(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    setError("");
    try {
      await request("/ops/v1/merchants", { opsSecret: input });
      setSecret(input);
      setInput("");
    } catch (err) {
      setError(err instanceof Error ? err.message : "Sign in failed");
    }
  }
  if (!secret)
    return (
      <LoginLayout kind="Operations">
        <p className="muted">
          Enter the operations secret to access the workspace.
        </p>
        <Form onSubmit={login} submit="Sign in">
          <Field label="Operations secret">
            <input
              type="password"
              value={input}
              onChange={(e) => setInput(e.target.value)}
              required
              autoComplete="current-password"
            />
          </Field>
          <Feedback error={error} />
        </Form>
      </LoginLayout>
    );
  const credentials = { opsSecret: secret };
  return (
    <Shell
      kind="Operations"
      nav={nav}
      active={page}
      onNavigate={setPage}
      identity={merchant || "Operations"}
      onLogout={() => {
        setSecret("");
        setMerchant("");
        setPage("directory");
      }}
      tools={<CurrencySelect value={currency} onChange={setCurrency} />}
    >
      {page === "directory" ? (
        <Directory
          credentials={credentials}
          select={(id) => {
            setMerchant(id);
            setPage("overview");
          }}
        />
      ) : !merchant ? (
        <>
          <PageHeading title="Select a merchant" />
          <Panel>
            <p className="muted">
              Choose a merchant in the directory to manage its operations.
            </p>
            <div className="button-row">
              <button className="primary" onClick={() => setPage("directory")}>
                Open directory
              </button>
            </div>
          </Panel>
        </>
      ) : (
        <Workspace
          key={merchant + page}
          credentials={credentials}
          merchant={merchant}
          currency={currency}
          page={page}
        />
      )}
    </Shell>
  );
}
function Directory({
  credentials,
  select,
}: {
  credentials: Credentials;
  select: (id: string) => void;
}) {
  const data = useResource<Merchant[]>("/ops/v1/merchants", credentials);
  const cmd = useCommands(credentials);
  async function create(e: FormEvent<HTMLFormElement>) {
    const f = values(e);
    const result = await cmd.execute<Merchant>("/ops/v1/merchants", {
      merchantId: f.id,
      legalName: f.name,
      country: f.country.toUpperCase(),
    });
    if (result) data.reload();
  }
  return (
    <>
      <PageHeading
        title="Merchant directory"
        description="Review merchant accounts and select a workspace."
        action={
          <button className="secondary" onClick={data.reload}>
            Refresh
          </button>
        }
      />
      <div className="grid two">
        <Panel
          title="Merchants"
          subtitle="Select a merchant to manage its operations."
        >
          <Feedback error={data.error} loading={data.loading} />
          <Table
            rows={data.data ?? []}
            rowKey={(m) => m.merchantId}
            onSelect={(m) => select(m.merchantId)}
            columns={[
              {
                label: "Business",
                render: (m) => (
                  <>
                    <strong>{m.legalName}</strong>
                    <div className="muted">{m.merchantId}</div>
                  </>
                ),
              },
              { label: "Country", render: (m) => m.country },
              { label: "Status", render: (m) => <Status value={m.status} /> },
            ]}
          />
        </Panel>
        <Panel
          title="Create merchant"
          subtitle="Start a new business onboarding application."
        >
          <Form onSubmit={create} submit="Create merchant" busy={cmd.busy}>
            <Field label="Merchant ID">
              <input name="id" required pattern="[A-Za-z0-9_-]{1,100}" />
            </Field>
            <Field label="Legal business name">
              <input name="name" required maxLength={200} />
            </Field>
            <Field label="Country code">
              <input
                name="country"
                required
                minLength={2}
                maxLength={2}
                placeholder="US"
              />
            </Field>
            <Feedback error={cmd.error} message={cmd.message} />
          </Form>
        </Panel>
      </div>
    </>
  );
}
function Workspace({
  credentials,
  merchant,
  currency,
  page,
}: {
  credentials: Credentials;
  merchant: string;
  currency: string;
  page: string;
}) {
  const base = opsPath(merchant);
  const profile = useResource<Merchant>(base, credentials);
  const cmd = useCommands(credentials);
  const [localError, setLocalError] = useState("");
  const [secret, setSecret] = useState("");
  const [challenge, setChallenge] = useState("");
  const [reviewReason, setReviewReason] = useState("");
  const [run, setRun] = useState("");
  const dashboard = useResource<Dashboard>(
    page === "overview"
      ? base + "/reports/dashboard?currency=" + currency
      : null,
    credentials,
  );
  const risk = useResource<RiskAssessment[]>(
    page === "risk" ? base + "/risk-assessments" : null,
    credentials,
  );
  const routes = useResource<
    {
      merchantId: string;
      currency: string;
      provider: string;
      revision: number;
      updatedAt: string;
    }[]
  >(page === "funds" ? base + "/provider-routes" : null, credentials);
  const paymentList = useResource<Payment[]>(
    page === "funds" ? base + "/payments?status=CAPTURED" : null,
    credentials,
  );
  const keys = useResource<
    {
      id: string;
      name: string;
      role: string;
      createdAt: string;
      revokedAt: string | null;
    }[]
  >(page === "access" ? base + "/api-keys" : null, credentials);
  const members = useResource<
    {
      id: string;
      email: string;
      displayName: string;
      role: string;
      status: string;
    }[]
  >(page === "access" ? base + "/members" : null, credentials);
  const payouts = useResource<Movement[]>(
    page === "funds" ? base + "/payouts" : null,
    credentials,
  );
  const disputes = useResource<Dispute[]>(
    page === "disputes" ? base + "/disputes" : null,
    credentials,
  );
  const runs = useResource<ReconciliationRun[]>(
    page === "reconciliation" ? base + "/reconciliation-runs" : null,
    credentials,
  );
  const issues = useResource<ReconciliationException[]>(
    page === "reconciliation" && run
      ? base + "/reconciliation-runs/" + run + "/exceptions"
      : null,
    credentials,
  );
  async function action(
    path: string,
    body?: unknown,
    method = "POST",
    idempotent = false,
  ) {
    setLocalError("");
    const result = await cmd.execute<unknown>(
      base + path,
      body,
      method,
      idempotent,
    );
    profile.reload();
    dashboard.reload();
    risk.reload();
    payouts.reload();
    routes.reload();
    disputes.reload();
    runs.reload();
    issues.reload();
    paymentList.reload();
    keys.reload();
    members.reload();
    return result;
  }
  function submit(callback: (f: Record<string, string>) => Promise<unknown>) {
    return (e: FormEvent<HTMLFormElement>) => {
      const f = values(e);
      setLocalError("");
      try {
        void callback(f).catch((err) =>
          setLocalError(err instanceof Error ? err.message : "Invalid input"),
        );
      } catch (err) {
        setLocalError(err instanceof Error ? err.message : "Invalid input");
      }
    };
  }
  return (
    <>
      <PageHeading
        title={nav.find((n) => n.id === page)?.label ?? page}
        description={
          profile.data ? profile.data.legalName + " · " + merchant : merchant
        }
        action={<Status value={profile.data?.status ?? "UNKNOWN"} />}
      />
      <Feedback error={profile.error} />
      <Feedback error={localError || cmd.error} message={cmd.message} />
      {page === "overview" && (
        <>
          <Feedback error={dashboard.error} loading={dashboard.loading} />
          <div className="grid metrics">
            <Metric
              label="Available"
              value={money(dashboard.data?.balance.availableMinor, currency)}
            />
            <Metric
              label="Pending"
              value={money(dashboard.data?.balance.pendingMinor, currency)}
            />
            <Metric
              label="Risk reviews"
              value={dashboard.data?.counts.riskReviews ?? "—"}
            />
            <Metric
              label="Open disputes"
              value={dashboard.data?.counts.openDisputes ?? "—"}
            />
          </div>
          <Panel title="Merchant lifecycle">
            <div className="button-row">
              {["submit", "approve", "reject", "suspend", "resume"].map((a) => (
                <button
                  key={a}
                  className="secondary"
                  disabled={cmd.busy}
                  onClick={() => void action("/" + a, {})}
                >
                  {a[0].toUpperCase() + a.slice(1)}
                </button>
              ))}
            </div>
          </Panel>
        </>
      )}
      {page === "risk" && (
        <div className="grid two">
          <Panel title="Risk assessments">
            <Feedback error={risk.error} loading={risk.loading} />
            <Field label="Review reason">
              <input
                value={reviewReason}
                onChange={(e) => setReviewReason(e.target.value)}
                placeholder="Reason for approval or rejection"
              />
            </Field>
            <Table
              rows={risk.data ?? []}
              rowKey={(r) => r.id}
              columns={[
                { label: "Payment", render: (r) => short(r.paymentId) },
                {
                  label: "Amount",
                  render: (r) => money(r.amountMinor, r.currency),
                },
                {
                  label: "Decision",
                  render: (r) => <Status value={r.status} />,
                },
                {
                  label: "Review",
                  render: (r) =>
                    r.status === "REVIEW" ? (
                      <div className="button-row">
                        <button
                          className="secondary compact"
                          disabled={!reviewReason.trim() || cmd.busy}
                          onClick={() =>
                            void action(
                              "/risk-assessments/" + r.id + "/approve",
                              { reason: reviewReason.trim() },
                            )
                          }
                        >
                          Approve
                        </button>
                        <button
                          className="danger compact"
                          disabled={!reviewReason.trim() || cmd.busy}
                          onClick={() =>
                            void action(
                              "/risk-assessments/" + r.id + "/reject",
                              { reason: reviewReason.trim() },
                            )
                          }
                        >
                          Reject
                        </button>
                      </div>
                    ) : (
                      r.reason
                    ),
                },
              ]}
            />
          </Panel>
          <Panel title="Configure risk policy">
            <Form
              onSubmit={submit(async (f) =>
                action(
                  "/risk-policies/" + currency,
                  {
                    maxAmountMinor: amount(f.max),
                    reviewAmountMinor: amount(f.review),
                    velocityLimit: amount(f.velocity),
                    windowSeconds: amount(f.window),
                  },
                  "PUT",
                ),
              )}
              submit="Save policy"
              busy={cmd.busy}
            >
              <Field label="Maximum amount in minor units">
                <input name="max" type="number" min="1" required />
              </Field>
              <Field label="Review amount in minor units">
                <input name="review" type="number" min="1" required />
              </Field>
              <Field label="Velocity limit">
                <input name="velocity" type="number" min="1" required />
              </Field>
              <Field label="Window in seconds">
                <input
                  name="window"
                  type="number"
                  min="1"
                  max="86400"
                  defaultValue="3600"
                  required
                />
              </Field>
            </Form>
          </Panel>
        </div>
      )}
      {page === "funds" && (
        <div className="stack">
          <div className="grid two">
            <Panel title="Payout requests">
              <Feedback error={payouts.error} loading={payouts.loading} />
              <Table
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
                            className="secondary compact"
                            key={a}
                            onClick={() =>
                              void action("/payouts/" + p.id + "/" + a, {})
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
                onSubmit={submit(async (f) =>
                  action(
                    "/settlements",
                    {
                      currency,
                      paymentIds: f.ids
                        .split(",")
                        .map((v) => v.trim())
                        .filter(Boolean),
                      feeMinor: amount(f.fee),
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
          <div className="grid two">
            <Panel
              title="Provider routes"
              subtitle="Configured payment provider by currency."
            >
              <Feedback error={routes.error} loading={routes.loading} />
              <Table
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
              subtitle={
                "The route applies to newly created payments in " +
                currency +
                "."
              }
            >
              <Form
                submit="Save route"
                busy={cmd.busy}
                onSubmit={submit(async (f) =>
                  action(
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
                  </select>
                </Field>
              </Form>
            </Panel>
          </div>
          <Panel
            title="Captured payments"
            subtitle="Copy a payment ID to use when creating a settlement."
          >
            <Feedback error={paymentList.error} loading={paymentList.loading} />
            <Table
              rows={paymentList.data ?? []}
              rowKey={(p) => p.id}
              columns={[
                { label: "Payment ID", render: (p) => <Code value={p.id} /> },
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
      {page === "disputes" && (
        <div className="grid two">
          <Panel title="Disputes">
            <Feedback error={disputes.error} loading={disputes.loading} />
            <Field label="Resolution reason">
              <input
                value={reviewReason}
                onChange={(e) => setReviewReason(e.target.value)}
                placeholder="Record the resolution reason"
              />
            </Field>
            <Table
              rows={disputes.data ?? []}
              rowKey={(d) => d.id}
              columns={[
                {
                  label: "Case",
                  render: (d) => (
                    <>
                      <strong>{short(d.id)}</strong>
                      <div className="muted">{d.reason}</div>
                    </>
                  ),
                },
                {
                  label: "Amount",
                  render: (d) => money(d.amountMinor, d.currency),
                },
                { label: "Deadline", render: (d) => date(d.deadline) },
                { label: "Status", render: (d) => <Status value={d.status} /> },
                {
                  label: "Resolve",
                  render: (d) =>
                    d.status === "EVIDENCE_SUBMITTED" ||
                    (d.status === "OPEN" &&
                      new Date(d.deadline) < new Date()) ? (
                      <div className="button-row">
                        {(d.status === "OPEN" ? ["LOST"] : ["WON", "LOST"]).map(
                          (outcome) => (
                            <button
                              className="secondary compact"
                              key={outcome}
                              disabled={!reviewReason.trim() || cmd.busy}
                              onClick={() =>
                                void action("/disputes/" + d.id + "/resolve", {
                                  outcome,
                                  reason: reviewReason.trim(),
                                })
                              }
                            >
                              {outcome.toLowerCase()}
                            </button>
                          ),
                        )}
                      </div>
                    ) : null,
                },
              ]}
            />
          </Panel>
          <Panel title="Register chargeback">
            <Form
              submit="Open dispute"
              busy={cmd.busy}
              onSubmit={submit(async (f) =>
                action("/disputes", {
                  paymentId: f.payment,
                  providerReference: f.reference,
                  amountMinor: amount(f.amount),
                  reason: f.reason,
                  deadline: new Date(f.deadline).toISOString(),
                }),
              )}
            >
              <Field label="Payment ID">
                <input name="payment" required />
              </Field>
              <Field label="Provider reference">
                <input name="reference" required />
              </Field>
              <Field label="Amount in minor units">
                <input name="amount" type="number" min="1" required />
              </Field>
              <Field label="Reason">
                <input name="reason" required />
              </Field>
              <Field label="Evidence deadline">
                <input name="deadline" type="datetime-local" required />
              </Field>
            </Form>
          </Panel>
        </div>
      )}
      {page === "reconciliation" && (
        <div className="stack">
          <div className="grid two">
            <Panel title="Import provider statement">
              <Form
                submit="Import statement"
                busy={cmd.busy}
                onSubmit={submit(async (f) =>
                  action(
                    "/reconciliation-runs/from-provider?" +
                      query({
                        currency,
                        from: new Date(f.from).toISOString(),
                        to: new Date(f.to).toISOString(),
                      }),
                  ),
                )}
              >
                <Field label="From">
                  <input name="from" type="datetime-local" required />
                </Field>
                <Field label="To">
                  <input name="to" type="datetime-local" required />
                </Field>
              </Form>
            </Panel>
            <Panel title="Import JSON statement">
              <Form
                submit="Import JSON"
                busy={cmd.busy}
                onSubmit={submit(async (f) =>
                  action("/reconciliation-runs", JSON.parse(f.json)),
                )}
              >
                <Field label="Statement JSON">
                  <textarea
                    name="json"
                    required
                    placeholder="Enter provider statement JSON"
                  />
                </Field>
              </Form>
            </Panel>
          </div>
          <Panel title="Reconciliation runs">
            <Feedback error={runs.error} loading={runs.loading} />
            <Table
              rows={runs.data ?? []}
              rowKey={(r) => r.id}
              onSelect={(r) => setRun(r.id)}
              columns={[
                { label: "Reference", render: (r) => r.providerReference },
                { label: "Currency", render: (r) => r.currency },
                { label: "Lines", render: (r) => r.lineCount },
                { label: "Exceptions", render: (r) => r.unresolvedCount },
                { label: "Status", render: (r) => <Status value={r.status} /> },
              ]}
            />
          </Panel>
          {run && (
            <Panel title={"Exceptions · " + short(run)}>
              <Feedback error={issues.error} loading={issues.loading} />
              <Field label="Investigation or resolution reason">
                <input
                  value={reviewReason}
                  onChange={(e) => setReviewReason(e.target.value)}
                  placeholder="Record the operational finding"
                />
              </Field>
              <Table
                rows={issues.data ?? []}
                rowKey={(i) => i.id}
                columns={[
                  { label: "Type", render: (i) => i.type.replaceAll("_", " ") },
                  { label: "Reference", render: (i) => short(i.reference) },
                  {
                    label: "Status",
                    render: (i) => <Status value={i.status} />,
                  },
                  {
                    label: "Action",
                    render: (i) =>
                      i.status !== "RESOLVED" ? (
                        <button
                          className="secondary compact"
                          disabled={!reviewReason.trim() || cmd.busy}
                          onClick={() =>
                            void action(
                              "/reconciliation-runs/" +
                                run +
                                "/exceptions/" +
                                i.id +
                                "/" +
                                (i.status === "OPEN"
                                  ? "investigate"
                                  : "resolve"),
                              { reason: reviewReason.trim() },
                            )
                          }
                        >
                          {i.status === "OPEN" ? "Investigate" : "Resolve"}
                        </button>
                      ) : (
                        i.reason
                      ),
                  },
                ]}
              />
            </Panel>
          )}
        </div>
      )}
      {page === "access" && (
        <div className="stack">
          <div className="grid two">
            <Panel
              title="Issue API key"
              subtitle="The token is displayed once after creation."
            >
              <Form
                submit="Issue key"
                busy={cmd.busy}
                onSubmit={submit(async (f) => {
                  const result = (await action("/api-keys", {
                    name: f.name,
                    role: f.role,
                  })) as { token?: string } | undefined;
                  if (result?.token) setSecret(result.token);
                })}
              >
                <Field label="Key name">
                  <input name="name" required />
                </Field>
                <Field label="Role">
                  <select name="role">
                    <option>ADMIN</option>
                    <option>PAYMENTS</option>
                    <option>READ_ONLY</option>
                  </select>
                </Field>
              </Form>
              {secret && (
                <>
                  <Code value={secret} />
                  <button
                    className="secondary compact"
                    onClick={() => setSecret("")}
                  >
                    Dismiss key
                  </button>
                </>
              )}
            </Panel>
            <Panel
              title="Invite member"
              subtitle="The challenge token is displayed once."
            >
              <Form
                submit="Invite member"
                busy={cmd.busy}
                onSubmit={submit(async (f) => {
                  const result = (await action("/members", {
                    email: f.email,
                    displayName: f.name,
                    role: f.role,
                  })) as { challengeToken?: string } | undefined;
                  if (result?.challengeToken)
                    setChallenge(result.challengeToken);
                })}
              >
                <Field label="Email">
                  <input name="email" type="email" required />
                </Field>
                <Field label="Display name">
                  <input name="name" required />
                </Field>
                <Field label="Role">
                  <select name="role">
                    <option>ADMIN</option>
                    <option>PAYMENTS</option>
                    <option>READ_ONLY</option>
                  </select>
                </Field>
              </Form>
              {challenge && (
                <>
                  <Code value={challenge} />
                  <button
                    className="secondary compact"
                    onClick={() => setChallenge("")}
                  >
                    Dismiss challenge
                  </button>
                </>
              )}
            </Panel>
          </div>
          <Panel title="API keys">
            <Feedback error={keys.error} loading={keys.loading} />
            <Table
              rows={keys.data ?? []}
              rowKey={(k) => k.id}
              columns={[
                { label: "Name", render: (k) => k.name },
                { label: "Role", render: (k) => k.role },
                { label: "Created", render: (k) => date(k.createdAt) },
                {
                  label: "Status",
                  render: (k) => (
                    <Status value={k.revokedAt ? "REVOKED" : "ACTIVE"} />
                  ),
                },
                {
                  label: "Action",
                  render: (k) =>
                    !k.revokedAt ? (
                      <button
                        className="danger compact"
                        onClick={() =>
                          void action("/api-keys/" + k.id, undefined, "DELETE")
                        }
                      >
                        Revoke
                      </button>
                    ) : null,
                },
              ]}
            />
          </Panel>
          <Panel title="Members">
            <Feedback error={members.error} loading={members.loading} />
            <Table
              rows={members.data ?? []}
              rowKey={(m) => m.id}
              columns={[
                {
                  label: "User",
                  render: (m) => (
                    <>
                      {m.displayName}
                      <div className="muted">{m.email}</div>
                    </>
                  ),
                },
                { label: "Status", render: (m) => <Status value={m.status} /> },
                {
                  label: "Role",
                  render: (m) => (
                    <select
                      aria-label={"Role for " + m.email}
                      value={m.role}
                      disabled={m.status === "REVOKED" || cmd.busy}
                      onChange={(e) =>
                        void action(
                          "/members/" + m.id + "/role",
                          { role: e.target.value },
                          "PATCH",
                        )
                      }
                    >
                      <option>ADMIN</option>
                      <option>PAYMENTS</option>
                      <option>READ_ONLY</option>
                    </select>
                  ),
                },
                {
                  label: "Action",
                  render: (m) =>
                    m.status !== "REVOKED" ? (
                      <div className="button-row">
                        <button
                          className="secondary compact"
                          disabled={cmd.busy}
                          onClick={async () => {
                            const result = (await action(
                              "/members/" +
                                m.id +
                                "/" +
                                (m.status === "INVITED"
                                  ? "invite-challenges"
                                  : "login-challenges"),
                            )) as { challengeToken?: string } | undefined;
                            if (result?.challengeToken)
                              setChallenge(result.challengeToken);
                          }}
                        >
                          Issue challenge
                        </button>
                        <button
                          className="danger compact"
                          onClick={() =>
                            void action("/members/" + m.id, undefined, "DELETE")
                          }
                        >
                          Revoke
                        </button>
                      </div>
                    ) : null,
                },
              ]}
            />
          </Panel>
        </div>
      )}
    </>
  );
}
