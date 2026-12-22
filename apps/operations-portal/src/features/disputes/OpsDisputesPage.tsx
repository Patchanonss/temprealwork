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
  Feedback,
  Field,
  Form,
  PageHeading,
  Panel,
  Status,
  Table,
} from "../../../../shared/ui";
import type { Dispute } from "../../../../shared/types";
import type { OpsCredentials } from "../auth/OpsLoginPage";

export function OpsDisputesPage({
  credentials,
  merchantId,
}: {
  credentials: OpsCredentials;
  merchantId: string;
}) {
  useDocumentTitle(`${merchantId} · Disputes | Operations Portal · Meridian Pay`);
  const base = opsPath(merchantId);
  const disputes = useResource<Dispute[]>(base + "/disputes", credentials);
  const cmd = useCommands(credentials);
  const [reviewReason, setReviewReason] = useState("");
  const [localError, setLocalError] = useState("");

  async function openDispute(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    setLocalError("");
    const f = Object.fromEntries(new FormData(e.currentTarget).entries()) as Record<
      string,
      string
    >;
    try {
      const res = await cmd.execute(base + "/disputes", {
        paymentId: f.payment,
        providerReference: f.reference,
        amountMinor: minor(f.amount),
        reason: f.reason,
        deadline: new Date(f.deadline).toISOString(),
      });
      if (res) {
        disputes.reload();
        e.currentTarget.reset();
      }
    } catch (err) {
      setLocalError(err instanceof Error ? err.message : "Invalid input");
    }
  }

  return (
    <>
      <PageHeading
        title="Disputes"
        description={`Manage chargebacks and resolutions for ${merchantId}.`}
        breadcrumbs={[
          { label: "Directory", to: "/directory" },
          {
            label: merchantId,
            to: `/merchants/${encodeURIComponent(merchantId)}/overview`,
          },
          { label: "Disputes" },
        ]}
        action={
          <button
            type="button"
            className="secondary compact"
            onClick={disputes.reload}
          >
            Refresh
          </button>
        }
      />
      <Feedback error={localError || cmd.error} message={cmd.message} />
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
          <div className="divider" />
          <Table
            caption="Merchant disputes"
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
                label: "Payment",
                render: (d) => (
                  <Link
                    to={`/merchants/${encodeURIComponent(merchantId)}/payments/${encodeURIComponent(d.paymentId)}`}
                    className="inline-link id-text"
                  >
                    {short(d.paymentId)}
                  </Link>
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
                  (d.status === "OPEN" && new Date(d.deadline) < new Date()) ? (
                    <div className="button-row">
                      {(d.status === "OPEN" ? ["LOST"] : ["WON", "LOST"]).map(
                        (outcome) => (
                          <button
                            type="button"
                            className="secondary compact"
                            key={outcome}
                            disabled={!reviewReason.trim() || cmd.busy}
                            onClick={async () => {
                              await cmd.execute(
                                `${base}/disputes/${d.id}/resolve`,
                                {
                                  outcome,
                                  reason: reviewReason.trim(),
                                },
                              );
                              disputes.reload();
                            }}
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
            onSubmit={openDispute}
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
    </>
  );
}
