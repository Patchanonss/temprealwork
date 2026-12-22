import { useEffect, useState, type FormEvent } from "react";
import {
  date,
  merchantPath,
  money,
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
  JsonBlock,
  PageHeading,
  Panel,
  Status,
  Table,
  Tabs,
} from "../../../../shared/ui";
import type {
  Dispute,
  DisputeEvidence,
  DisputeHistoryItem,
} from "../../../../shared/types";
import type { MerchantCredentials } from "../auth/LoginPage";

export function DisputesPage({
  credentials,
  disputeId,
}: {
  credentials: MerchantCredentials;
  disputeId?: string;
}) {
  useDocumentTitle(
    disputeId
      ? `Dispute ${short(disputeId)} | Merchant Portal · Meridian Pay`
      : "Disputes | Merchant Portal · Meridian Pay",
  );
  const navigate = useNavigate();
  const base = merchantPath(credentials.merchantId) + "/disputes";
  const disputes = useResource<Dispute[]>(base, credentials);
  const [id, setId] = useState(disputeId ?? "");
  const [detailTab, setDetailTab] = useState("evidence");

  useEffect(() => {
    if (disputeId !== undefined) setId(disputeId);
  }, [disputeId]);

  const detail = useResource<Dispute>(
    id ? base + "/" + encodeURIComponent(id) : null,
    credentials,
  );
  const evidence = useResource<DisputeEvidence[]>(
    id ? base + "/" + encodeURIComponent(id) + "/evidence" : null,
    credentials,
  );
  const history = useResource<DisputeHistoryItem[]>(
    id && detailTab === "history"
      ? base + "/" + encodeURIComponent(id) + "/history"
      : null,
    credentials,
  );
  const accounting = useResource<unknown>(
    id && detailTab === "accounting"
      ? base + "/" + encodeURIComponent(id) + "/accounting"
      : null,
    credentials,
  );

  const [reference, setReference] = useState("");
  const [description, setDescription] = useState("");
  const commands = useCommands(credentials);

  async function addEvidence(e: FormEvent<HTMLFormElement>) {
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
      history.reload();
    }
  }

  return (
    <>
      <PageHeading
        title="Disputes"
        description="Review chargebacks, submit evidence, and inspect dispute history and accounting."
        breadcrumbs={
          id
            ? [{ label: "Disputes", to: "/disputes" }, { label: short(id) }]
            : undefined
        }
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
      <Feedback error={commands.error} message={commands.message} />
      <Panel title="Dispute cases">
        <Feedback error={disputes.error} loading={disputes.loading} />
        <Table
          caption="Dispute cases"
          rows={disputes.data ?? []}
          rowKey={(r) => r.id}
          onSelect={(r) => {
            setId(r.id);
            navigate(`/disputes/${encodeURIComponent(r.id)}`);
          }}
          columns={[
            {
              label: "Case",
              render: (r) => (
                <Link
                  to={`/disputes/${encodeURIComponent(r.id)}`}
                  className="inline-link"
                  onClick={(e) => e.stopPropagation()}
                >
                  {r.providerReference}
                </Link>
              ),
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
            <Feedback error={detail.error} loading={detail.loading} />
            {detail.data && (
              <>
                <Code value={detail.data.id} />
                <div className="detail-list">
                  <div>
                    <span>Payment</span>
                    <strong>
                      <Link
                        to={`/payments/${encodeURIComponent(detail.data.paymentId)}`}
                        className="inline-link id-text"
                      >
                        {short(detail.data.paymentId)}
                      </Link>
                    </strong>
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
                      type="button"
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
                      type="button"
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
          <Panel title="Case records">
            <Tabs
              label="Dispute details"
              active={detailTab}
              onChange={setDetailTab}
              tabs={[
                { id: "evidence", label: "Evidence" },
                { id: "history", label: "History" },
                { id: "accounting", label: "Accounting" },
              ]}
            />
            {detailTab === "evidence" && (
              <>
                {detail.data?.status === "OPEN" && (
                  <>
                    <Form
                      onSubmit={addEvidence}
                      submit="Add evidence"
                      busy={commands.busy}
                    >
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
                    <div className="divider" />
                  </>
                )}
                <Table
                  caption="Dispute evidence"
                  rows={evidence.data ?? []}
                  rowKey={(r) => r.id}
                  columns={[
                    { label: "Reference", render: (r) => r.reference },
                    { label: "Description", render: (r) => r.description },
                    { label: "Added", render: (r) => date(r.createdAt) },
                  ]}
                />
              </>
            )}
            {detailTab === "history" && (
              <>
                <Feedback error={history.error} loading={history.loading} />
                <Table
                  caption="Dispute history"
                  rows={history.data ?? []}
                  rowKey={(h) => h.id}
                  columns={[
                    { label: "Action", render: (h) => h.action },
                    {
                      label: "Transition",
                      render: (h) => `${h.fromStatus} → ${h.toStatus}`,
                    },
                    { label: "Reason", render: (h) => h.reason ?? "—" },
                    { label: "When", render: (h) => date(h.createdAt) },
                  ]}
                />
              </>
            )}
            {detailTab === "accounting" && (
              <>
                <Feedback
                  error={accounting.error}
                  loading={accounting.loading}
                />
                {accounting.data !== undefined ? (
                  <JsonBlock value={accounting.data} />
                ) : (
                  <p className="muted">No accounting entries loaded.</p>
                )}
              </>
            )}
          </Panel>
        </div>
      )}
    </>
  );
}
