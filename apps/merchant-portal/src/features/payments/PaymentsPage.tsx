import { useEffect, useState, type FormEvent } from "react";
import {
  date,
  merchantPath,
  merchantV2Path,
  minor,
  money,
  query,
  short,
  useCommands,
  useResource,
} from "../../../../shared/api";
import {
  Link,
  useDocumentTitle,
  useNavigate,
} from "../../../../shared/router";
import {
  Code,
  Feedback,
  Field,
  Form,
  ModalDialog,
  PageHeading,
  Panel,
  Status,
  Table,
} from "../../../../shared/ui";
import type {
  JournalEntry,
  Movement,
  Payment,
  PaymentPage,
  ProviderAssignment,
  RefundAllocation,
} from "../../../../shared/types";
import type { MerchantCredentials } from "../auth/LoginPage";

export function PaymentsPage({
  credentials,
  currency,
  paymentId,
}: {
  credentials: MerchantCredentials;
  currency: string;
  paymentId?: string;
}) {
  useDocumentTitle(
    paymentId
      ? `Payment ${short(paymentId)} | Merchant Portal · Meridian Pay`
      : "Payments | Merchant Portal · Meridian Pay",
  );
  const navigate = useNavigate();
  const baseV1 = merchantPath(credentials.merchantId) + "/payments";
  const baseV2 = merchantV2Path(credentials.merchantId) + "/payments";

  const [apiVersion, setApiVersion] = useState<"v2" | "v1">("v2");
  const [status, setStatus] = useState("");
  const [cursor, setCursor] = useState("");
  const [selectedId, setSelectedId] = useState(paymentId ?? "");
  const [amount, setAmount] = useState("1000");
  const [actionAmount, setActionAmount] = useState("");
  const [scenario, setScenario] = useState("APPROVE");
  const [validation, setValidation] = useState("");
  const [journalOpen, setJournalOpen] = useState(false);

  useEffect(() => {
    if (paymentId !== undefined) setSelectedId(paymentId);
  }, [paymentId]);

  const listQuery = query({
    ...(status ? { status } : {}),
    limit: "25",
    ...(cursor ? { cursor } : {}),
  });
  const paymentsV2 = useResource<PaymentPage>(
    apiVersion === "v2" ? baseV2 + (listQuery ? "?" + listQuery : "") : null,
    credentials,
  );
  const paymentsV1 = useResource<Payment[]>(
    apiVersion === "v1" ? baseV1 + (status ? "?status=" + status : "") : null,
    credentials,
  );
  const paymentRows =
    apiVersion === "v2" ? (paymentsV2.data?.items ?? []) : (paymentsV1.data ?? []);
  const listError = apiVersion === "v2" ? paymentsV2.error : paymentsV1.error;
  const listLoading =
    apiVersion === "v2" ? paymentsV2.loading : paymentsV1.loading;

  const selectedBase = apiVersion === "v2" ? baseV2 : baseV1;
  const selected = useResource<Payment>(
    selectedId ? selectedBase + "/" + encodeURIComponent(selectedId) : null,
    credentials,
  );
  const result = selected.data;

  const assignment = useResource<ProviderAssignment>(
    result ? baseV1 + "/" + result.id + "/provider" : null,
    credentials,
  );
  const journal = useResource<JournalEntry[]>(
    result && journalOpen ? baseV1 + "/" + result.id + "/journal" : null,
    credentials,
  );
  const refunds = useResource<Movement[]>(
    result &&
      (result.status === "CAPTURED" || result.status === "PARTIALLY_CAPTURED")
      ? baseV1 + "/" + result.id + "/refunds"
      : null,
    credentials,
  );
  const allocation = useResource<RefundAllocation>(
    result &&
      (result.status === "CAPTURED" || result.status === "PARTIALLY_CAPTURED")
      ? baseV1 + "/" + result.id + "/refund-allocation"
      : null,
    credentials,
  );

  const commands = useCommands(credentials);

  function reloadAll() {
    paymentsV2.reload();
    paymentsV1.reload();
    selected.reload();
    assignment.reload();
    refunds.reload();
    allocation.reload();
  }

  async function create(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    setValidation("");
    try {
      const payment = await commands.execute<Payment>(
        selectedBase,
        { amountMinor: minor(amount), currency, scenario },
        "POST",
        true,
      );
      if (payment) {
        setSelectedId(payment.id);
        setActionAmount(String(payment.amountMinor));
        navigate(`/payments/${encodeURIComponent(payment.id)}`);
        reloadAll();
      }
    } catch (e) {
      setValidation((e as Error).message);
    }
  }

  async function act(
    action: string,
    withAmount = false,
    useV1 = false,
    extraBody?: Record<string, unknown>,
  ) {
    setValidation("");
    if (!result) return;
    try {
      const targetBase = useV1 ? baseV1 : selectedBase;
      const body = withAmount
        ? { amountMinor: minor(actionAmount), ...extraBody }
        : extraBody;
      const updated = await commands.execute(
        targetBase + "/" + result.id + "/" + action,
        body,
        "POST",
        true,
      );
      if (updated) reloadAll();
    } catch (e) {
      setValidation((e as Error).message);
    }
  }

  const canCapture =
    result &&
    ["AUTHORIZED", "PARTIALLY_CAPTURED"].includes(result.status);
  const canRefund =
    result &&
    ["CAPTURED", "PARTIALLY_CAPTURED"].includes(result.status);

  return (
    <>
      <PageHeading
        title="Payments"
        description="Create v1/v2 payment intents, manage authorization, SCA challenges, multi-capture, reversals, journals, and refunds."
        breadcrumbs={
          paymentId
            ? [
                { label: "Payments", to: "/payments" },
                { label: short(paymentId) },
              ]
            : undefined
        }
        action={
          <div className="button-row">
            <select
              aria-label="Payments API version"
              value={apiVersion}
              onChange={(e) => {
                setApiVersion(e.target.value as "v1" | "v2");
                setCursor("");
              }}
            >
              <option value="v2">Payments v2</option>
              <option value="v1">Payments v1</option>
            </select>
            <button
              type="button"
              className="secondary compact"
              onClick={reloadAll}
            >
              Refresh
            </button>
          </div>
        }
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
                    "SCA_CHALLENGE",
                    "TIMEOUT_ONCE",
                    "DUPLICATE_CALLBACK",
                  ].map((x) => (
                    <option key={x}>{x}</option>
                  ))}
                </select>
              </Field>
            </div>
            <p className="muted">
              Currency: {currency} · API: {apiVersion.toUpperCase()}
            </p>
          </Form>
        </Panel>
        <Panel
          title="Payment details"
          action={
            result && (
              <button
                type="button"
                className="secondary compact"
                onClick={() => setJournalOpen(true)}
              >
                View journal
              </button>
            )
          }
        >
          <Field label="Payment ID">
            <input
              value={selectedId}
              onChange={(e) => {
                const v = e.target.value;
                setSelectedId(v);
                if (v.trim()) {
                  navigate(`/payments/${encodeURIComponent(v.trim())}`, {
                    replace: true,
                  });
                } else {
                  navigate("/payments", { replace: true });
                }
              }}
              placeholder="Select a payment or paste its UUID"
            />
          </Field>
          <Feedback error={selected.error} loading={selected.loading} />
          {result && (
            <>
              <Code value={result.id} />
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
                    {assignment.data?.failoverFrom
                      ? ` (failover from ${assignment.data.failoverFrom})`
                      : ""}
                  </strong>
                </div>
                {result.expiresAt && (
                  <div>
                    <span>Authorization expires</span>
                    <strong>{date(result.expiresAt)}</strong>
                  </div>
                )}
              </div>
              {(canCapture || canRefund) && (
                <Field
                  label={
                    canCapture
                      ? "Capture / reverse amount (minor units)"
                      : "Refund amount (minor units)"
                  }
                >
                  <input
                    type="number"
                    min="1"
                    value={actionAmount}
                    placeholder={String(result.amountMinor)}
                    onChange={(e) => setActionAmount(e.target.value)}
                  />
                </Field>
              )}
              <div className="button-row">
                {result.status === "CREATED" && (
                  <button
                    type="button"
                    className="primary"
                    disabled={commands.busy}
                    onClick={() => act("authorize")}
                  >
                    Authorize
                  </button>
                )}
                {result.status === "SCA_REQUIRED" && (
                  <button
                    type="button"
                    className="primary"
                    disabled={commands.busy}
                    onClick={() =>
                      act("sca/complete", false, false, { outcome: "AUTHENTICATED" })
                    }
                  >
                    Complete 3DS / SCA
                  </button>
                )}
                {canCapture && (
                  <button
                    type="button"
                    className="primary"
                    disabled={commands.busy}
                    onClick={() => act("capture", true)}
                  >
                    Capture
                  </button>
                )}
                {apiVersion === "v2" && canCapture && (
                  <button
                    type="button"
                    className="secondary"
                    disabled={commands.busy}
                    onClick={() => act("reverse", false, false, {})}
                  >
                    Reverse
                  </button>
                )}
                {["CREATED", "AUTHORIZED"].includes(result.status) && (
                  <button
                    type="button"
                    className="danger"
                    disabled={commands.busy}
                    onClick={() => act("cancel", false, true)}
                  >
                    Cancel
                  </button>
                )}
                {canRefund && (
                  <button
                    type="button"
                    className="primary"
                    disabled={commands.busy}
                    onClick={() => act("refunds", true, true)}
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
                onChange={(e) => {
                  setStatus(e.target.value);
                  setCursor("");
                }}
              >
                <option value="">All statuses</option>
                {[
                  "CREATED",
                  "SCA_REQUIRED",
                  "AUTHORIZED",
                  "PARTIALLY_CAPTURED",
                  "CAPTURED",
                  "REVERSED",
                  "EXPIRED",
                  "CANCELED",
                  "DECLINED",
                ].map((s) => (
                  <option key={s}>{s}</option>
                ))}
              </select>
              {apiVersion === "v2" && paymentsV2.data?.nextCursor && (
                <button
                  type="button"
                  className="secondary compact"
                  onClick={() => setCursor(paymentsV2.data!.nextCursor!)}
                >
                  Next page
                </button>
              )}
              {cursor && (
                <button
                  type="button"
                  className="secondary compact"
                  onClick={() => setCursor("")}
                >
                  First page
                </button>
              )}
            </div>
          }
        >
          <Feedback error={listError} loading={listLoading} />
          <Table
            caption="Merchant payments"
            rows={paymentRows}
            rowKey={(r) => r.id}
            onSelect={(r) => {
              setSelectedId(r.id);
              setActionAmount(String(r.amountMinor - r.capturedMinor || r.amountMinor));
              navigate(`/payments/${encodeURIComponent(r.id)}`);
            }}
            columns={[
              {
                label: "Payment ID",
                render: (r) => (
                  <Link
                    to={`/payments/${encodeURIComponent(r.id)}`}
                    className="inline-link id-text"
                    onClick={(e) => e.stopPropagation()}
                  >
                    {short(r.id)}
                  </Link>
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
        {canRefund && (
          <div className="grid two">
            <Panel title="Refund history">
              <Feedback error={refunds.error} />
              <Table
                caption="Payment refunds"
                rows={refunds.data ?? []}
                rowKey={(r) => r.id}
                columns={[
                  {
                    label: "Refund ID",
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
                  { label: "Status", render: (r) => <Status value={r.status} /> },
                  { label: "Created", render: (r) => date(r.createdAt) },
                ]}
              />
            </Panel>
            <Panel title="Refund allocation breakdown">
              <Feedback error={allocation.error} loading={allocation.loading} />
              {allocation.data ? (
                <div className="detail-list">
                  <div>
                    <span>Captured</span>
                    <strong>
                      {money(allocation.data.capturedMinor, result!.currency)}
                    </strong>
                  </div>
                  <div>
                    <span>Refunded</span>
                    <strong>
                      {money(allocation.data.refundedMinor, result!.currency)}
                    </strong>
                  </div>
                  <div>
                    <span>Remaining refundable</span>
                    <strong>
                      {money(
                        allocation.data.remainingRefundableMinor,
                        result!.currency,
                      )}
                    </strong>
                  </div>
                  <div>
                    <span>From pending / available</span>
                    <strong>
                      {money(allocation.data.fromPendingMinor, result!.currency)}{" "}
                      /{" "}
                      {money(
                        allocation.data.fromAvailableMinor,
                        result!.currency,
                      )}
                    </strong>
                  </div>
                </div>
              ) : (
                <p className="muted">No refund allocation data available.</p>
              )}
            </Panel>
          </div>
        )}
      </div>
      <ModalDialog
        open={journalOpen}
        title={`Payment journal · ${short(result?.id)}`}
        onClose={() => setJournalOpen(false)}
      >
        <Feedback error={journal.error} loading={journal.loading} />
        <Table
          caption="Payment journal entries"
          rows={journal.data ?? []}
          rowKey={(j) => j.id}
          columns={[
            {
              label: "Entry",
              render: (j) => <Status value={j.entryType ?? "POSTED"} />,
            },
            {
              label: "Postings",
              render: (j) =>
                (j.postings ?? [])
                  .map(
                    (p) =>
                      `${p.side} ${p.account} ${money(p.amountMinor, j.currency)}`,
                  )
                  .join(" · "),
            },
            {
              label: "Occurred",
              render: (j) => date(j.occurredAt ?? j.createdAt),
            },
          ]}
        />
      </ModalDialog>
    </>
  );
}
