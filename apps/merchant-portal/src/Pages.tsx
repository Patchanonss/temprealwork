import { useState, type FormEvent } from "react";
import {
  date,
  merchantPath,
  minor,
  money,
  period,
  query,
  request,
  short,
  useCommands,
  useResource,
  type Credentials,
} from "../../shared/api";
import {
  Code,
  Feedback,
  Field,
  Form,
  Metric,
  PageHeading,
  Panel,
  Status,
  Table,
} from "../../shared/ui";
import type {
  Activity,
  Balance,
  Beneficiary,
  Delivery,
  Dispute,
  Movement,
  Payment,
  Statement,
  Subscription,
} from "../../shared/types";

type Props = {
  credentials: Extract<Credentials, { token: string }>;
  currency: string;
};
const refresh = (reload: () => void) => (
  <button className="secondary compact" onClick={reload}>
    Refresh
  </button>
);
const activityColumns = (currency: string) => [
  { label: "Type", render: (r: Activity) => <Status value={r.type} /> },
  {
    label: "Reference",
    render: (r: Activity) => (
      <span className="id-text" title={r.reference}>
        {short(r.reference)}
      </span>
    ),
  },
  { label: "Amount", render: (r: Activity) => money(r.amountMinor, currency) },
  { label: "Fee", render: (r: Activity) => money(r.feeMinor, currency) },
  { label: "Posted", render: (r: Activity) => date(r.occurredAt) },
];
const movementColumns = [
  {
    label: "Reference",
    render: (r: Movement) => (
      <span className="id-text" title={r.id}>
        {short(r.id)}
      </span>
    ),
  },
  {
    label: "Amount",
    render: (r: Movement) => money(r.amountMinor, r.currency),
  },
  { label: "Status", render: (r: Movement) => <Status value={r.status} /> },
  { label: "Created", render: (r: Movement) => date(r.createdAt) },
];

export function Overview({ credentials, currency }: Props) {
  const base = merchantPath(credentials.merchantId);
  const [range, setRange] = useState(() => period(30));
  const balance = useResource<Balance>(
    base + "/balances/" + currency,
    credentials,
  );
  const statement = useResource<Statement>(
    base + "/reports/statement?" + query({ currency, ...range, limit: "10" }),
    credentials,
  );
  const reload = () => {
    balance.reload();
    setRange(period(30));
  };
  return (
    <>
      <PageHeading
        title="Overview"
        description="Current merchant balances and recent posted activity."
        action={refresh(reload)}
      />
      <Feedback error={balance.error} loading={balance.loading} />
      <div className="grid metrics">
        <Metric
          label="Available funds"
          value={money(balance.data?.availableMinor, currency)}
          detail="Ready for payout"
        />
        <Metric
          label="Pending funds"
          value={money(balance.data?.pendingMinor, currency)}
          detail="Awaiting settlement"
        />
        <Metric
          label="Reserved funds"
          value={money(balance.data?.reservedMinor, currency)}
          detail="Outstanding movements"
        />
        <Metric
          label="Dispute debt"
          value={money(balance.data?.outstandingDisputeDebtMinor, currency)}
          detail="Outstanding receivable"
        />
      </div>
      <Panel
        title="Posted activity"
        subtitle="Posted financial journal activity · Last 30 days"
      >
        <Feedback error={statement.error} loading={statement.loading} />
        <Table
          rows={statement.data?.items.slice().reverse() ?? []}
          rowKey={(r) => r.journalId}
          columns={activityColumns(currency)}
        />
      </Panel>
    </>
  );
}

export function Payments({ credentials, currency }: Props) {
  const base = merchantPath(credentials.merchantId) + "/payments";
  const [status, setStatus] = useState("");
  const payments = useResource<Payment[]>(
    base + (status ? "?status=" + status : ""),
    credentials,
  );
  const [selectedId, setSelectedId] = useState("");
  const selected = useResource<Payment>(
    selectedId ? base + "/" + selectedId : null,
    credentials,
  );
  const [amount, setAmount] = useState("1000");
  const [capture, setCapture] = useState("");
  const [scenario, setScenario] = useState("APPROVE");
  const [validation, setValidation] = useState("");
  const commands = useCommands(credentials);
  const result = selected.data;
  const assignment = useResource<{
    provider: string;
    routeRevision: number | null;
  }>(result ? base + "/" + result.id + "/provider" : null, credentials);
  async function create(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    setValidation("");
    try {
      const payment = await commands.execute<Payment>(
        base,
        { amountMinor: minor(amount), currency, scenario },
        "POST",
        true,
      );
      if (payment) {
        setSelectedId(payment.id);
        setCapture(String(payment.amountMinor));
        payments.reload();
      }
    } catch (e) {
      setValidation((e as Error).message);
    }
  }
  async function act(action: string, withAmount = false) {
    setValidation("");
    if (!result) return;
    try {
      const updated = await commands.execute(
        base + "/" + result.id + "/" + action,
        withAmount ? { amountMinor: minor(capture) } : undefined,
        "POST",
        true,
      );
      if (updated) {
        selected.reload();
        payments.reload();
      }
    } catch (e) {
      setValidation((e as Error).message);
    }
  }
  const refunds = useResource<Movement[]>(
    result?.status === "CAPTURED" ? base + "/" + result.id + "/refunds" : null,
    credentials,
  );
  const refund = async () => {
    await act("refunds", true);
    refunds.reload();
  };
  return (
    <>
      <PageHeading
        title="Payments"
        description="Create payment intents and manage authorization, capture and refunds."
      />
      <Feedback
        error={validation || commands.error}
        message={commands.message}
      />
      <div className="grid two">
        <Panel title="Create payment">
          <Form submit="Create payment" onSubmit={create} busy={commands.busy}>
            <div className="inline-fields">
              <Field label="Amount (minor units)">
                <input
                  value={amount}
                  type="number"
                  min="1"
                  required
                  onChange={(e) => setAmount(e.target.value)}
                />
              </Field>
              <Field label="Simulation scenario">
                <select
                  value={scenario}
                  onChange={(e) => setScenario(e.target.value)}
                >
                  {[
                    "APPROVE",
                    "DECLINE",
                    "TIMEOUT_ONCE",
                    "DUPLICATE_CALLBACK",
                  ].map((x) => (
                    <option key={x}>{x}</option>
                  ))}
                </select>
              </Field>
            </div>
            <p className="muted">
              Currency: {currency}. The payment is created before authorization.
            </p>
          </Form>
        </Panel>
        <Panel title="Payment details">
          <Field label="Payment ID">
            <input
              value={selectedId}
              onChange={(e) => setSelectedId(e.target.value)}
              placeholder="Select a payment or paste its UUID"
            />
          </Field>
          <Feedback error={selected.error} loading={selected.loading} />
          {result && (
            <>
              <div className="detail-list">
                <div>
                  <span>Amount</span>
                  <strong>{money(result.amountMinor, result.currency)}</strong>
                </div>
                <div>
                  <span>Status</span>
                  <Status value={result.status} />
                </div>
                <div>
                  <span>Authorized</span>
                  <strong>
                    {money(result.authorizedMinor, result.currency)}
                  </strong>
                </div>
                <div>
                  <span>Captured</span>
                  <strong>
                    {money(result.capturedMinor, result.currency)}
                  </strong>
                </div>
                <div>
                  <span>Provider</span>
                  <strong>
                    {assignment.data?.provider.replaceAll("_", " ") ?? "—"}
                  </strong>
                </div>
              </div>
              {(result.status === "AUTHORIZED" ||
                result.status === "CAPTURED") && (
                <Field
                  label={
                    result.status === "AUTHORIZED"
                      ? "Capture amount (minor units)"
                      : "Refund amount (minor units)"
                  }
                >
                  <input
                    type="number"
                    min="1"
                    value={capture}
                    placeholder={String(result.amountMinor)}
                    onChange={(e) => setCapture(e.target.value)}
                  />
                </Field>
              )}
              <div className="button-row">
                {result.status === "CREATED" && (
                  <button
                    className="primary"
                    disabled={commands.busy}
                    onClick={() => act("authorize")}
                  >
                    Authorize
                  </button>
                )}
                {result.status === "AUTHORIZED" && (
                  <button
                    className="primary"
                    disabled={commands.busy}
                    onClick={() => act("capture", true)}
                  >
                    Capture
                  </button>
                )}
                {["CREATED", "AUTHORIZED"].includes(result.status) && (
                  <button
                    className="danger"
                    disabled={commands.busy}
                    onClick={() => act("cancel")}
                  >
                    Cancel
                  </button>
                )}
                {result.status === "CAPTURED" && (
                  <button
                    className="primary"
                    disabled={commands.busy}
                    onClick={refund}
                  >
                    Refund
                  </button>
                )}
              </div>
            </>
          )}
        </Panel>
      </div>
      <div className="stack">
        <Panel
          title="Payment list"
          action={
            <div className="button-row">
              <select
                aria-label="Filter status"
                value={status}
                onChange={(e) => setStatus(e.target.value)}
              >
                <option value="">All statuses</option>
                {[
                  "CREATED",
                  "AUTHORIZED",
                  "CAPTURED",
                  "CANCELED",
                  "DECLINED",
                ].map((s) => (
                  <option key={s}>{s}</option>
                ))}
              </select>
              {refresh(payments.reload)}
            </div>
          }
        >
          <Feedback error={payments.error} loading={payments.loading} />
          <Table
            rows={payments.data ?? []}
            rowKey={(r) => r.id}
            onSelect={(r) => {
              setSelectedId(r.id);
              setCapture(String(r.amountMinor));
            }}
            columns={[
              {
                label: "Payment ID",
                render: (r) => (
                  <span className="id-text" title={r.id}>
                    {short(r.id)}
                  </span>
                ),
              },
              {
                label: "Amount",
                render: (r) => money(r.amountMinor, r.currency),
              },
              {
                label: "Authorized",
                render: (r) => money(r.authorizedMinor, r.currency),
              },
              {
                label: "Captured",
                render: (r) => money(r.capturedMinor, r.currency),
              },
              { label: "Status", render: (r) => <Status value={r.status} /> },
            ]}
          />
        </Panel>
        {result?.status === "CAPTURED" && (
          <Panel title="Refund history">
            <Feedback error={refunds.error} />
            <Table
              rows={refunds.data ?? []}
              rowKey={(r) => r.id}
              columns={movementColumns}
            />
          </Panel>
        )}
      </div>
    </>
  );
}

export function MoneyMovement({ credentials, currency }: Props) {
  const base = merchantPath(credentials.merchantId);
  const balance = useResource<Balance>(
    base + "/balances/" + currency,
    credentials,
  );
  const beneficiaries = useResource<Beneficiary[]>(
    base + "/beneficiaries",
    credentials,
  );
  const payouts = useResource<Movement[]>(base + "/payouts", credentials);
  const settlements = useResource<Movement[]>(
    base + "/settlements",
    credentials,
  );
  const [name, setName] = useState("");
  const [reference, setReference] = useState("");
  const [beneficiary, setBeneficiary] = useState("");
  const [amount, setAmount] = useState("");
  const [validation, setValidation] = useState("");
  const commands = useCommands(credentials);
  async function add(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const b = await commands.execute<Beneficiary>(
      base + "/beneficiaries",
      { name, bankReference: reference, currency },
      "POST",
      true,
    );
    if (b) {
      setBeneficiary(b.id);
      beneficiaries.reload();
      setName("");
      setReference("");
    }
  }
  async function payout(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    setValidation("");
    try {
      const p = await commands.execute(
        base + "/payouts",
        { beneficiaryId: beneficiary, amountMinor: minor(amount) },
        "POST",
        true,
      );
      if (p) {
        payouts.reload();
        balance.reload();
        setAmount("");
      }
    } catch (e) {
      setValidation((e as Error).message);
    }
  }
  return (
    <>
      <PageHeading
        title="Money movement"
        description="Manage beneficiaries and request payouts from settled funds."
        action={refresh(() => {
          balance.reload();
          payouts.reload();
          settlements.reload();
          beneficiaries.reload();
        })}
      />
      <div className="grid metrics">
        <Metric
          label="Available"
          value={money(balance.data?.availableMinor, currency)}
        />
        <Metric
          label="Pending"
          value={money(balance.data?.pendingMinor, currency)}
        />
        <Metric
          label="Reserved"
          value={money(balance.data?.reservedMinor, currency)}
        />
        <Metric
          label="Dispute debt"
          value={money(balance.data?.outstandingDisputeDebtMinor, currency)}
        />
      </div>
      <Feedback
        error={validation || commands.error || balance.error}
        message={commands.message}
      />
      <div className="grid two">
        <Panel title="New beneficiary">
          <Form submit="Add beneficiary" onSubmit={add} busy={commands.busy}>
            <Field label="Name">
              <input
                required
                value={name}
                onChange={(e) => setName(e.target.value)}
              />
            </Field>
            <Field label="Simulated bank reference">
              <input
                required
                value={reference}
                onChange={(e) => setReference(e.target.value)}
              />
            </Field>
            <p className="muted">Currency: {currency}</p>
          </Form>
        </Panel>
        <Panel title="Request payout">
          <Form submit="Request payout" onSubmit={payout} busy={commands.busy}>
            <Field label="Beneficiary">
              <select
                required
                value={beneficiary}
                onChange={(e) => setBeneficiary(e.target.value)}
              >
                <option value="">Select beneficiary</option>
                {beneficiaries.data
                  ?.filter((b) => b.currency === currency)
                  .map((b) => (
                    <option key={b.id} value={b.id}>
                      {b.name} · {b.currency}
                    </option>
                  ))}
              </select>
            </Field>
            <Field label="Amount (minor units)">
              <input
                required
                min="1"
                type="number"
                value={amount}
                onChange={(e) => setAmount(e.target.value)}
              />
            </Field>
            <p className="muted">
              Operations must approve and execute the request. Funds are
              reserved immediately.
            </p>
          </Form>
        </Panel>
      </div>
      <div className="stack">
        <Panel title="Payout history">
          <Feedback error={payouts.error} />
          <Table
            rows={payouts.data ?? []}
            rowKey={(r) => r.id}
            columns={movementColumns}
          />
        </Panel>
        <Panel title="Settlements">
          <Feedback error={settlements.error} />
          <Table
            rows={settlements.data ?? []}
            rowKey={(r) => r.id}
            columns={[
              ...movementColumns,
              { label: "Fee", render: (r) => money(r.feeMinor, r.currency) },
            ]}
          />
        </Panel>
      </div>
    </>
  );
}

export function Disputes({ credentials }: Props) {
  const base = merchantPath(credentials.merchantId) + "/disputes";
  const disputes = useResource<Dispute[]>(base, credentials);
  const [id, setId] = useState("");
  const detail = useResource<Dispute>(id ? base + "/" + id : null, credentials);
  const evidence = useResource<
    { id: string; reference: string; description: string; createdAt: string }[]
  >(id ? base + "/" + id + "/evidence" : null, credentials);
  const [reference, setReference] = useState("");
  const [description, setDescription] = useState("");
  const commands = useCommands(credentials);
  async function add(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    if (
      await commands.execute(base + "/" + id + "/evidence", {
        reference,
        description,
      })
    ) {
      evidence.reload();
      setReference("");
      setDescription("");
    }
  }
  async function act(action: string) {
    if (await commands.execute(base + "/" + id + "/" + action)) {
      detail.reload();
      disputes.reload();
    }
  }
  return (
    <>
      <PageHeading
        title="Disputes"
        description="Review chargebacks and prepare evidence before the deadline."
        action={refresh(disputes.reload)}
      />
      <Feedback error={commands.error} message={commands.message} />
      <Panel title="Dispute cases">
        <Feedback error={disputes.error} loading={disputes.loading} />
        <Table
          rows={disputes.data ?? []}
          rowKey={(r) => r.id}
          onSelect={(r) => setId(r.id)}
          columns={[
            {
              label: "Case",
              render: (r) => <span title={r.id}>{r.providerReference}</span>,
            },
            {
              label: "Amount",
              render: (r) => money(r.amountMinor, r.currency),
            },
            { label: "Status", render: (r) => <Status value={r.status} /> },
            { label: "Evidence deadline", render: (r) => date(r.deadline) },
            { label: "Reason", render: (r) => r.reason },
          ]}
        />
      </Panel>
      {id && (
        <div className="grid two">
          <Panel title="Case details">
            <Feedback error={detail.error} />
            {detail.data && (
              <>
                <Code value={detail.data.id} />
                <div className="detail-list">
                  <div>
                    <span>Payment</span>
                    <strong>{short(detail.data.paymentId)}</strong>
                  </div>
                  <div>
                    <span>Status</span>
                    <Status value={detail.data.status} />
                  </div>
                  <div>
                    <span>Chargeback</span>
                    <strong>
                      {money(detail.data.amountMinor, detail.data.currency)}
                    </strong>
                  </div>
                  <div>
                    <span>Debt</span>
                    <strong>
                      {money(
                        detail.data.chargedDebtMinor,
                        detail.data.currency,
                      )}
                    </strong>
                  </div>
                </div>
                <div className="button-row">
                  {detail.data.status === "OPEN" && (
                    <button
                      className="primary"
                      disabled={commands.busy}
                      onClick={() => act("submit")}
                    >
                      Submit evidence
                    </button>
                  )}
                  {["OPEN", "EVIDENCE_SUBMITTED"].includes(
                    detail.data.status,
                  ) && (
                    <button
                      className="danger"
                      disabled={commands.busy}
                      onClick={() => act("accept")}
                    >
                      Accept liability
                    </button>
                  )}
                </div>
              </>
            )}
          </Panel>
          <Panel title="Evidence">
            {detail.data?.status === "OPEN" && (
              <Form onSubmit={add} submit="Add evidence" busy={commands.busy}>
                <Field label="Reference">
                  <input
                    required
                    value={reference}
                    onChange={(e) => setReference(e.target.value)}
                  />
                </Field>
                <Field label="Description">
                  <textarea
                    required
                    value={description}
                    onChange={(e) => setDescription(e.target.value)}
                  />
                </Field>
              </Form>
            )}
            <div className="divider" />
            <Table
              rows={evidence.data ?? []}
              rowKey={(r) => r.id}
              columns={[
                { label: "Reference", render: (r) => r.reference },
                { label: "Description", render: (r) => r.description },
                { label: "Added", render: (r) => date(r.createdAt) },
              ]}
            />
          </Panel>
        </div>
      )}
    </>
  );
}

export function Statements({ credentials, currency }: Props) {
  const base = merchantPath(credentials.merchantId) + "/reports/statement";
  const [initial] = useState(() => period(30));
  const [from, setFrom] = useState(initial.from.slice(0, 10));
  const [to, setTo] = useState(
    new Date(Date.now() + 86400000).toISOString().slice(0, 10),
  );
  const [range, setRange] = useState({
    from: from + "T00:00:00Z",
    to: to + "T00:00:00Z",
  });
  const [cursor, setCursor] = useState("");
  const [downloadError, setDownloadError] = useState("");
  const [busy, setBusy] = useState(false);
  const statement = useResource<Statement>(
    base +
      "?" +
      query({
        currency,
        ...range,
        limit: "100",
        ...(cursor ? { cursor } : {}),
      }),
    credentials,
  );
  function apply(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    setCursor("");
    setRange({ from: from + "T00:00:00Z", to: to + "T00:00:00Z" });
  }
  async function download() {
    setBusy(true);
    setDownloadError("");
    try {
      const r = await fetch(base + ".csv?" + query({ currency, ...range }), {
        headers: { Authorization: "Bearer " + credentials.token },
      });
      if (!r.ok) throw new Error("CSV export failed (" + r.status + ")");
      const blob = await r.blob();
      const url = URL.createObjectURL(blob);
      const a = document.createElement("a");
      a.href = url;
      a.download = credentials.merchantId + "-" + currency + "-statement.csv";
      a.click();
      URL.revokeObjectURL(url);
    } catch (e) {
      setDownloadError((e as Error).message);
    } finally {
      setBusy(false);
    }
  }
  return (
    <>
      <PageHeading
        title="Statements"
        description="Posted activity, opening and closing balances, and CSV exports."
        action={
          <button className="primary" disabled={busy} onClick={download}>
            {busy ? "Exporting…" : "Download CSV"}
          </button>
        }
      />
      <Feedback
        error={downloadError || statement.error}
        loading={statement.loading}
      />
      <Panel title="Statement period">
        <Form submit="Apply period" onSubmit={apply}>
          <div className="inline-fields">
            <Field label="From (inclusive)">
              <input
                type="date"
                required
                value={from}
                onChange={(e) => setFrom(e.target.value)}
              />
            </Field>
            <Field label="To (exclusive)">
              <input
                type="date"
                required
                value={to}
                onChange={(e) => setTo(e.target.value)}
              />
            </Field>
          </div>
        </Form>
      </Panel>
      <div className="grid metrics">
        <Metric
          label="Opening pending"
          value={money(statement.data?.opening.pendingMinor, currency)}
        />
        <Metric
          label="Closing pending"
          value={money(statement.data?.closing.pendingMinor, currency)}
        />
        <Metric
          label="Opening available"
          value={money(statement.data?.opening.availableMinor, currency)}
        />
        <Metric
          label="Closing available"
          value={money(statement.data?.closing.availableMinor, currency)}
        />
      </div>
      <Panel
        title="Financial activity"
        action={
          statement.data?.nextCursor ? (
            <button
              className="secondary"
              onClick={() => setCursor(statement.data!.nextCursor!)}
            >
              Next page
            </button>
          ) : cursor ? (
            <button className="secondary" onClick={() => setCursor("")}>
              First page
            </button>
          ) : undefined
        }
      >
        <Table
          rows={statement.data?.items ?? []}
          rowKey={(r) => r.journalId}
          columns={activityColumns(currency)}
        />
      </Panel>
    </>
  );
}

export function Webhooks({ credentials }: Props) {
  const base = merchantPath(credentials.merchantId) + "/webhook-subscriptions";
  const subscriptions = useResource<Subscription[]>(base, credentials);
  const [name, setName] = useState("");
  const [url, setURL] = useState(
    "http://127.0.0.1:8084/simulator/webhooks/" +
      credentials.merchantId +
      "/success",
  );
  const [events, setEvents] = useState("payment.captured");
  const [secret, setSecret] = useState("");
  const [selected, setSelected] = useState("");
  const [delivery, setDelivery] = useState("");
  const deliveries = useResource<Delivery[]>(
    selected ? base + "/" + selected + "/deliveries" : null,
    credentials,
  );
  const attempts = useResource<
    {
      attemptNumber: number;
      startedAt: string;
      finishedAt: string | null;
      outcome: string;
      statusCode: number | null;
      error: string | null;
    }[]
  >(
    selected && delivery
      ? base + "/" + selected + "/deliveries/" + delivery + "/attempts"
      : null,
    credentials,
  );
  const commands = useCommands(credentials);
  async function create(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const s = await commands.execute<Subscription>(base, {
      name,
      url,
      eventTypes: events
        .split(",")
        .map((v) => v.trim())
        .filter(Boolean),
    });
    if (s) {
      setSecret(s.signingSecret ?? "");
      setSelected(s.id);
      subscriptions.reload();
      setName("");
    }
  }
  async function disable(id: string) {
    await commands.execute(base + "/" + id, undefined, "DELETE");
    subscriptions.reload();
    deliveries.reload();
  }
  async function retry(id: string) {
    await commands.execute(
      base + "/" + selected + "/deliveries/" + id + "/retry",
    );
    deliveries.reload();
  }
  return (
    <>
      <PageHeading
        title="Webhooks"
        description="Receive signed financial events and monitor delivery attempts."
        action={refresh(() => {
          subscriptions.reload();
          deliveries.reload();
          attempts.reload();
        })}
      />
      <Feedback error={commands.error} message={commands.message} />
      <div className="grid two">
        <Panel title="New subscription">
          <Form
            onSubmit={create}
            submit="Create subscription"
            busy={commands.busy}
          >
            <Field label="Name">
              <input
                required
                value={name}
                onChange={(e) => setName(e.target.value)}
                placeholder="Payment events"
              />
            </Field>
            <Field
              label="Target URL"
              hint="Use the local simulator or another configured webhook origin."
            >
              <input
                required
                type="url"
                value={url}
                onChange={(e) => setURL(e.target.value)}
              />
            </Field>
            <Field
              label="Event types"
              hint="Comma-separated event names, or * for all financial events."
            >
              <input
                required
                value={events}
                onChange={(e) => setEvents(e.target.value)}
              />
            </Field>
          </Form>
          {secret && (
            <>
              <div className="divider" />
              <p className="muted">Signing secret · displayed once</p>
              <Code value={secret} />
              <button
                className="secondary compact"
                onClick={() => setSecret("")}
              >
                Dismiss secret
              </button>
            </>
          )}
        </Panel>
        <Panel title="Subscriptions">
          <Feedback error={subscriptions.error} />
          <Table
            rows={subscriptions.data ?? []}
            rowKey={(r) => r.id}
            onSelect={(r) => {
              setSelected(r.id);
              setDelivery("");
            }}
            columns={[
              { label: "Name", render: (r) => r.name },
              { label: "Events", render: (r) => r.eventTypes.join(", ") },
              {
                label: "Status",
                render: (r) => (
                  <Status value={r.active ? "ACTIVE" : "DISABLED"} />
                ),
              },
              {
                label: "Action",
                render: (r) =>
                  r.active ? (
                    <button
                      className="danger compact"
                      onClick={(e) => {
                        e.stopPropagation();
                        disable(r.id);
                      }}
                    >
                      Disable
                    </button>
                  ) : null,
              },
            ]}
          />
        </Panel>
      </div>
      {selected && (
        <div className="stack">
          <Panel title="Delivery history" action={refresh(deliveries.reload)}>
            <Feedback error={deliveries.error} />
            <Table
              rows={deliveries.data ?? []}
              rowKey={(r) => r.id}
              onSelect={(r) => setDelivery(r.id)}
              columns={[
                { label: "Event", render: (r) => r.eventType },
                {
                  label: "ID",
                  render: (r) => (
                    <span title={r.eventId}>{short(r.eventId)}</span>
                  ),
                },
                { label: "Status", render: (r) => <Status value={r.status} /> },
                { label: "Attempts", render: (r) => r.attemptCount },
                { label: "HTTP", render: (r) => r.lastStatusCode ?? "—" },
                {
                  label: "Action",
                  render: (r) =>
                    r.status === "DEAD" ? (
                      <button
                        className="secondary compact"
                        onClick={(e) => {
                          e.stopPropagation();
                          retry(r.id);
                        }}
                      >
                        Retry
                      </button>
                    ) : null,
                },
              ]}
            />
          </Panel>
          {delivery && (
            <Panel title="Attempt details">
              <Table
                rows={attempts.data ?? []}
                rowKey={(r) => String(r.attemptNumber)}
                columns={[
                  { label: "Attempt", render: (r) => r.attemptNumber },
                  { label: "Started", render: (r) => date(r.startedAt) },
                  { label: "Outcome", render: (r) => r.outcome ?? "In flight" },
                  { label: "HTTP", render: (r) => r.statusCode ?? "—" },
                  { label: "Error", render: (r) => r.error ?? "—" },
                ]}
              />
            </Panel>
          )}
        </div>
      )}
    </>
  );
}
