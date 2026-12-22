import { useState, type FormEvent } from "react";
import {
  date,
  merchantPath,
  money,
  period,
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
  Metric,
  PageHeading,
  Panel,
  Status,
  Table,
} from "../../../../shared/ui";
import type { Activity, ExportJob, Statement } from "../../../../shared/types";
import type { MerchantCredentials } from "../auth/LoginPage";

export function StatementsPage({
  credentials,
  currency,
}: {
  credentials: MerchantCredentials;
  currency: string;
}) {
  useDocumentTitle("Statements | Merchant Portal · Meridian Pay");
  const reportsBase = merchantPath(credentials.merchantId) + "/reports";
  const base = reportsBase + "/statement";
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
  const [exportJobId, setExportJobId] = useState("");
  const commands = useCommands(credentials);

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

  const exportJob = useResource<ExportJob>(
    exportJobId ? reportsBase + "/exports/" + encodeURIComponent(exportJobId) : null,
    credentials,
  );

  function apply(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    setCursor("");
    setRange({ from: from + "T00:00:00Z", to: to + "T00:00:00Z" });
  }

  async function downloadCsv(url: string, filename: string) {
    setBusy(true);
    setDownloadError("");
    try {
      const r = await fetch(url, {
        headers: { Authorization: "Bearer " + credentials.token },
      });
      if (!r.ok) throw new Error("CSV export failed (" + r.status + ")");
      const blob = await r.blob();
      const objectUrl = URL.createObjectURL(blob);
      const a = document.createElement("a");
      a.href = objectUrl;
      a.download = filename;
      a.click();
      URL.revokeObjectURL(objectUrl);
    } catch (e) {
      setDownloadError((e as Error).message);
    } finally {
      setBusy(false);
    }
  }

  async function createAsyncExport() {
    const job = await commands.execute<ExportJob>(
      reportsBase + "/exports",
      { currency, from: range.from, to: range.to },
      "POST",
    );
    if (job?.jobId) {
      setExportJobId(job.jobId);
    }
  }

  return (
    <>
      <PageHeading
        title="Statements"
        description="Posted activity, opening and closing balances, direct CSV downloads, and asynchronous export jobs."
        action={
          <div className="button-row">
            <button
              type="button"
              className="secondary"
              disabled={commands.busy}
              onClick={createAsyncExport}
            >
              Start async export
            </button>
            <button
              type="button"
              className="primary"
              disabled={busy}
              onClick={() =>
                downloadCsv(
                  base + ".csv?" + query({ currency, ...range }),
                  credentials.merchantId + "-" + currency + "-statement.csv",
                )
              }
            >
              {busy ? "Exporting…" : "Download CSV"}
            </button>
          </div>
        }
      />
      <Feedback
        error={downloadError || commands.error || statement.error}
        message={commands.message}
        loading={statement.loading}
      />
      <div className="grid two">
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
        <Panel
          title="Async export job"
          subtitle="Track large statement exports prepared asynchronously by reporting-worker."
          action={
            exportJobId && (
              <button
                type="button"
                className="secondary compact"
                onClick={exportJob.reload}
              >
                Poll status
              </button>
            )
          }
        >
          <Field label="Export job ID">
            <input
              value={exportJobId}
              onChange={(e) => setExportJobId(e.target.value)}
              placeholder="Start an async export or paste a job ID"
            />
          </Field>
          <Feedback error={exportJob.error} loading={exportJob.loading} />
          {exportJob.data && (
            <div className="detail-list">
              <div>
                <span>Status</span>
                <Status value={exportJob.data.status} />
              </div>
              <div>
                <span>Rows</span>
                <strong>{exportJob.data.rowCount ?? "—"}</strong>
              </div>
              {exportJob.data.status === "COMPLETED" && (
                <div>
                  <span>Download</span>
                  <button
                    type="button"
                    className="primary compact"
                    disabled={busy}
                    onClick={() =>
                      downloadCsv(
                        reportsBase +
                          "/exports/" +
                          encodeURIComponent(exportJob.data!.jobId) +
                          "/download",
                        `export-${exportJob.data!.jobId}.csv`,
                      )
                    }
                  >
                    Download export CSV
                  </button>
                </div>
              )}
            </div>
          )}
        </Panel>
      </div>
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
              type="button"
              className="secondary"
              onClick={() => setCursor(statement.data!.nextCursor!)}
            >
              Next page
            </button>
          ) : cursor ? (
            <button
              type="button"
              className="secondary"
              onClick={() => setCursor("")}
            >
              First page
            </button>
          ) : undefined
        }
      >
        <Table
          caption="Financial statement activity"
          rows={statement.data?.items ?? []}
          rowKey={(r) => r.journalId}
          columns={[
            { label: "Type", render: (r: Activity) => <Status value={r.type} /> },
            {
              label: "Reference",
              render: (r: Activity) =>
                r.paymentId ? (
                  <Link
                    to={`/payments/${encodeURIComponent(r.paymentId)}`}
                    className="inline-link id-text"
                  >
                    {short(r.paymentId)}
                  </Link>
                ) : (
                  <span className="id-text" title={r.reference}>
                    {short(r.reference)}
                  </span>
                ),
            },
            {
              label: "Amount",
              render: (r: Activity) => money(r.amountMinor, currency),
            },
            {
              label: "Fee",
              render: (r: Activity) => money(r.feeMinor, currency),
            },
            { label: "Posted", render: (r: Activity) => date(r.occurredAt) },
          ]}
        />
      </Panel>
    </>
  );
}
