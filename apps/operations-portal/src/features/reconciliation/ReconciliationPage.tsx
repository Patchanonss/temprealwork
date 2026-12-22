import { useState, type FormEvent } from "react";
import {
  date,
  isUuid,
  minor,
  money,
  opsPath,
  query,
  short,
  useCommands,
  useResource,
} from "../../../../shared/api";
import { Link, useDocumentTitle } from "../../../../shared/router";
import {
  Feedback,
  Field,
  Form,
  JsonBlock,
  ModalDialog,
  PageHeading,
  Panel,
  Status,
  Table,
  Tabs,
} from "../../../../shared/ui";
import type {
  ReconciliationAdjustment,
  ReconciliationException,
  ReconciliationLine,
  ReconciliationRun,
} from "../../../../shared/types";
import type { OpsCredentials } from "../auth/OpsLoginPage";

function hasPaymentReference(ex: ReconciliationException): boolean {
  if (!ex.reference || !ex.reference.trim()) return false;
  return (
    ex.activityType === "PAYMENT" ||
    ex.activityType === "CAPTURE" ||
    isUuid(ex.reference)
  );
}

export function ReconciliationPage({
  credentials,
  merchantId,
  currency,
}: {
  credentials: OpsCredentials;
  merchantId: string;
  currency: string;
}) {
  useDocumentTitle(
    `${merchantId} · Reconciliation | Operations Portal · Meridian Pay`,
  );
  const base = opsPath(merchantId);
  const [tab, setTab] = useState("runs");
  const [run, setRun] = useState("");
  const [reviewReason, setReviewReason] = useState("");
  const [historyExceptionId, setHistoryExceptionId] = useState("");
  const [localError, setLocalError] = useState("");
  const cmd = useCommands(credentials);

  const runs = useResource<ReconciliationRun[]>(
    base + "/reconciliation-runs",
    credentials,
  );
  const lines = useResource<ReconciliationLine[]>(
    run ? `${base}/reconciliation-runs/${run}/lines` : null,
    credentials,
  );
  const issues = useResource<ReconciliationException[]>(
    run ? `${base}/reconciliation-runs/${run}/exceptions` : null,
    credentials,
  );
  const exceptionHistory = useResource<unknown[]>(
    run && historyExceptionId
      ? `${base}/reconciliation-runs/${run}/exceptions/${historyExceptionId}/history`
      : null,
    credentials,
  );
  const adjustments = useResource<ReconciliationAdjustment[]>(
    tab === "adjustments" ? base + "/adjustments" : null,
    credentials,
  );

  function reloadAll() {
    runs.reload();
    lines.reload();
    issues.reload();
    adjustments.reload();
  }

  async function importProvider(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    setLocalError("");
    const f = Object.fromEntries(new FormData(e.currentTarget).entries()) as Record<
      string,
      string
    >;
    const res = await cmd.execute(
      base +
        "/reconciliation-runs/from-provider?" +
        query({
          currency,
          from: new Date(f.from).toISOString(),
          to: new Date(f.to).toISOString(),
        }),
    );
    if (res) reloadAll();
  }

  async function importJson(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    setLocalError("");
    const f = Object.fromEntries(new FormData(e.currentTarget).entries()) as Record<
      string,
      string
    >;
    try {
      const parsed = JSON.parse(f.json);
      const res = await cmd.execute(base + "/reconciliation-runs", parsed);
      if (res) reloadAll();
    } catch (err) {
      setLocalError(err instanceof Error ? err.message : "Invalid JSON");
    }
  }

  async function createAdjustment(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    setLocalError("");
    const f = Object.fromEntries(new FormData(e.currentTarget).entries()) as Record<
      string,
      string
    >;
    try {
      const res = await cmd.execute(base + "/adjustments", {
        currency,
        amountMinor: minor(f.amount),
        direction: f.direction,
        reason: f.reason,
      });
      if (res) {
        adjustments.reload();
        e.currentTarget.reset();
      }
    } catch (err) {
      setLocalError(err instanceof Error ? err.message : "Invalid input");
    }
  }

  return (
    <>
      <PageHeading
        title="Reconciliation"
        description={`Import provider statements, investigate exceptions (with direct payment links), and manage adjustments for ${merchantId}.`}
        breadcrumbs={[
          { label: "Directory", to: "/directory" },
          {
            label: merchantId,
            to: `/merchants/${encodeURIComponent(merchantId)}/overview`,
          },
          { label: "Reconciliation" },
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
        label="Reconciliation sections"
        active={tab}
        onChange={setTab}
        tabs={[
          { id: "runs", label: "Statements & Exceptions" },
          { id: "adjustments", label: "Adjustments (4-Eyes)" },
        ]}
      />
      {tab === "runs" && (
        <div className="stack">
          <div className="grid two">
            <Panel title="Import provider statement">
              <Form
                submit="Import statement"
                busy={cmd.busy}
                onSubmit={importProvider}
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
              <Form submit="Import JSON" busy={cmd.busy} onSubmit={importJson}>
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
          <Panel
            title="Reconciliation runs"
            subtitle="Select a run to inspect its statement lines and exceptions."
          >
            <Feedback error={runs.error} loading={runs.loading} />
            <Table
              caption="Reconciliation runs"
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
            <>
              <Panel
                title={`Exceptions · ${short(run)}`}
                subtitle="Open linked payments directly to investigate discrepancies."
              >
                <Feedback error={issues.error} loading={issues.loading} />
                <Field label="Investigation or resolution reason">
                  <input
                    value={reviewReason}
                    onChange={(e) => setReviewReason(e.target.value)}
                    placeholder="Record the operational finding"
                  />
                </Field>
                <div className="divider" />
                <Table
                  caption="Reconciliation exceptions"
                  rows={issues.data ?? []}
                  rowKey={(i) => i.id}
                  columns={[
                    {
                      label: "Type",
                      render: (i) => i.type.replaceAll("_", " "),
                    },
                    {
                      label: "Reference",
                      render: (i) =>
                        hasPaymentReference(i) ? (
                          <Link
                            to={`/merchants/${encodeURIComponent(merchantId)}/payments/${encodeURIComponent(i.reference)}`}
                            className="inline-link id-text"
                            aria-label={`Open payment ${i.reference}`}
                          >
                            {short(i.reference)} ↗
                          </Link>
                        ) : (
                          <span className="id-text" title={i.reference}>
                            {i.reference ? short(i.reference) : "—"}
                          </span>
                        ),
                    },
                    {
                      label: "Expected / Actual",
                      render: (i) =>
                        `${money(i.expectedMinor, currency)} / ${money(i.actualMinor, currency)}`,
                    },
                    {
                      label: "Status",
                      render: (i) => <Status value={i.status} />,
                    },
                    {
                      label: "Action",
                      render: (i) => (
                        <div className="button-row">
                          {i.status !== "RESOLVED" ? (
                            <button
                              type="button"
                              className="secondary compact"
                              disabled={!reviewReason.trim() || cmd.busy}
                              onClick={async () => {
                                await cmd.execute(
                                  `${base}/reconciliation-runs/${run}/exceptions/${i.id}/${
                                    i.status === "OPEN"
                                      ? "investigate"
                                      : "resolve"
                                  }`,
                                  { reason: reviewReason.trim() },
                                );
                                reloadAll();
                              }}
                            >
                              {i.status === "OPEN" ? "Investigate" : "Resolve"}
                            </button>
                          ) : (
                            <span>{i.reason}</span>
                          )}
                          <button
                            type="button"
                            className="secondary compact"
                            onClick={() => setHistoryExceptionId(i.id)}
                          >
                            History
                          </button>
                        </div>
                      ),
                    },
                  ]}
                />
              </Panel>
              <Panel title={`Statement lines · ${short(run)}`}>
                <Feedback error={lines.error} loading={lines.loading} />
                <Table
                  caption="Statement lines"
                  rows={lines.data ?? []}
                  rowKey={(l) => l.id}
                  columns={[
                    { label: "Activity", render: (l) => l.activityType },
                    {
                      label: "Reference",
                      render: (l) =>
                        l.reference && isUuid(l.reference) ? (
                          <Link
                            to={`/merchants/${encodeURIComponent(merchantId)}/payments/${encodeURIComponent(l.reference)}`}
                            className="inline-link id-text"
                          >
                            {short(l.reference)}
                          </Link>
                        ) : (
                          short(l.reference)
                        ),
                    },
                    {
                      label: "Amount",
                      render: (l) => money(l.amountMinor, currency),
                    },
                    {
                      label: "Fee",
                      render: (l) => money(l.feeMinor, currency),
                    },
                    {
                      label: "Match",
                      render: (l) => (
                        <Status value={l.matched ? "MATCHED" : "EXCEPTIONS"} />
                      ),
                    },
                  ]}
                />
              </Panel>
            </>
          )}
        </div>
      )}
      {tab === "adjustments" && (
        <div className="grid two">
          <Panel title="Reconciliation adjustments">
            <Feedback error={adjustments.error} loading={adjustments.loading} />
            <Table
              caption="Reconciliation adjustments"
              rows={adjustments.data ?? []}
              rowKey={(a) => a.id}
              columns={[
                { label: "ID", render: (a) => short(a.id) },
                {
                  label: "Amount",
                  render: (a) =>
                    `${a.direction} ${money(a.amountMinor, a.currency)}`,
                },
                { label: "Reason", render: (a) => a.reason },
                { label: "Status", render: (a) => <Status value={a.status} /> },
                { label: "Created", render: (a) => date(a.createdAt) },
                {
                  label: "Decision",
                  render: (a) =>
                    a.status === "PENDING" ? (
                      <div className="button-row">
                        <button
                          type="button"
                          className="secondary compact"
                          disabled={cmd.busy}
                          onClick={async () => {
                            await cmd.execute(
                              `${base}/adjustments/${a.id}/approve`,
                              {},
                            );
                            adjustments.reload();
                          }}
                        >
                          Approve
                        </button>
                        <button
                          type="button"
                          className="danger compact"
                          disabled={cmd.busy}
                          onClick={async () => {
                            await cmd.execute(
                              `${base}/adjustments/${a.id}/reject`,
                              {},
                            );
                            adjustments.reload();
                          }}
                        >
                          Reject
                        </button>
                      </div>
                    ) : (
                      a.approvedBy ?? "—"
                    ),
                },
              ]}
            />
          </Panel>
          <Panel title="Request reconciliation adjustment">
            <Form
              submit="Request adjustment"
              busy={cmd.busy}
              onSubmit={createAdjustment}
            >
              <Field label="Direction">
                <select name="direction">
                  <option value="CREDIT">CREDIT</option>
                  <option value="DEBIT">DEBIT</option>
                </select>
              </Field>
              <Field label="Amount (minor units)">
                <input name="amount" type="number" min="1" required />
              </Field>
              <Field label="Reason">
                <input
                  name="reason"
                  required
                  placeholder="Provider fee discrepancy adjustment"
                />
              </Field>
            </Form>
          </Panel>
        </div>
      )}
      <ModalDialog
        open={Boolean(historyExceptionId)}
        title={`Exception history · ${short(historyExceptionId)}`}
        onClose={() => setHistoryExceptionId("")}
      >
        <Feedback
          error={exceptionHistory.error}
          loading={exceptionHistory.loading}
        />
        {exceptionHistory.data && <JsonBlock value={exceptionHistory.data} />}
      </ModalDialog>
    </>
  );
}
