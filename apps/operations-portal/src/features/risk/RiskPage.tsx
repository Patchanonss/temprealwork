import { useState, type FormEvent } from "react";
import {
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
  JsonBlock,
  ModalDialog,
  PageHeading,
  Panel,
  Status,
  Table,
  Tabs,
} from "../../../../shared/ui";
import type {
  RiskAssessment,
  RiskExplanation,
  RiskPolicy,
  RiskRule,
} from "../../../../shared/types";
import type { OpsCredentials } from "../auth/OpsLoginPage";

export function RiskPage({
  credentials,
  merchantId,
  currency,
}: {
  credentials: OpsCredentials;
  merchantId: string;
  currency: string;
}) {
  useDocumentTitle(`${merchantId} · Risk | Operations Portal · Meridian Pay`);
  const base = opsPath(merchantId);
  const [tab, setTab] = useState("assessments");
  const [reviewReason, setReviewReason] = useState("");
  const [assignee, setAssignee] = useState("");
  const [explainId, setExplainId] = useState("");
  const [historyId, setHistoryId] = useState("");
  const [localError, setLocalError] = useState("");

  const assessments = useResource<RiskAssessment[]>(
    base + "/risk-assessments",
    credentials,
  );
  const policy = useResource<RiskPolicy>(
    base + "/risk-policies/" + currency,
    credentials,
  );
  const rules = useResource<RiskRule[]>(base + "/risk-rules", credentials);
  const explanation = useResource<RiskExplanation>(
    explainId ? `${base}/risk-assessments/${explainId}/explain` : null,
    credentials,
  );
  const history = useResource<unknown[]>(
    historyId ? `${base}/risk-assessments/${historyId}/history` : null,
    credentials,
  );
  const cmd = useCommands(credentials);

  function reloadAll() {
    assessments.reload();
    policy.reload();
    rules.reload();
  }

  async function savePolicy(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    setLocalError("");
    const f = Object.fromEntries(new FormData(e.currentTarget).entries()) as Record<
      string,
      string
    >;
    try {
      const res = await cmd.execute(
        base + "/risk-policies/" + currency,
        {
          maxAmountMinor: minor(f.max),
          reviewAmountMinor: minor(f.review),
          velocityLimit: minor(f.velocity),
          windowSeconds: minor(f.window),
        },
        "PUT",
      );
      if (res) policy.reload();
    } catch (err) {
      setLocalError(err instanceof Error ? err.message : "Invalid input");
    }
  }

  async function createRule(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const f = Object.fromEntries(new FormData(e.currentTarget).entries()) as Record<
      string,
      string
    >;
    const res = await cmd.execute(base + "/risk-rules", {
      name: f.name,
      dimension: f.dimension,
      operator: f.operator,
      threshold: f.threshold,
      action: f.action,
      priority: Number(f.priority || 10),
    });
    if (res) {
      rules.reload();
      e.currentTarget.reset();
    }
  }

  async function updateTier(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const f = Object.fromEntries(new FormData(e.currentTarget).entries()) as Record<
      string,
      string
    >;
    await cmd.execute(base + "/risk-tier", { tier: f.tier }, "PUT");
  }

  return (
    <>
      <PageHeading
        title="Risk review & policies"
        description={`Review flagged payments, explain decisions, and manage risk policies and rules for ${merchantId}.`}
        breadcrumbs={[
          { label: "Directory", to: "/directory" },
          {
            label: merchantId,
            to: `/merchants/${encodeURIComponent(merchantId)}/overview`,
          },
          { label: "Risk" },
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
        label="Risk sections"
        active={tab}
        onChange={setTab}
        tabs={[
          { id: "assessments", label: "Assessments" },
          { id: "policy", label: "Policy & Tier" },
          { id: "rules", label: "Multi-dimension Rules" },
        ]}
      />
      {tab === "assessments" && (
        <Panel title="Risk assessments">
          <Feedback error={assessments.error} loading={assessments.loading} />
          <div className="inline-fields">
            <Field label="Review / escalation reason">
              <input
                value={reviewReason}
                onChange={(e) => setReviewReason(e.target.value)}
                placeholder="Reason for approve, reject, or escalate"
              />
            </Field>
            <Field label="Assignee (optional)">
              <input
                value={assignee}
                onChange={(e) => setAssignee(e.target.value)}
                placeholder="analyst@meridian.local"
              />
            </Field>
          </div>
          <div className="divider" />
          <Table
            caption="Risk assessments"
            rows={assessments.data ?? []}
            rowKey={(r) => r.id}
            columns={[
              {
                label: "Payment",
                render: (r) => (
                  <Link
                    to={`/merchants/${encodeURIComponent(merchantId)}/payments/${encodeURIComponent(r.paymentId)}`}
                    className="inline-link id-text"
                  >
                    {short(r.paymentId)}
                  </Link>
                ),
              },
              {
                label: "Amount",
                render: (r) => money(r.amountMinor, r.currency),
              },
              { label: "Decision", render: (r) => <Status value={r.status} /> },
              { label: "Assignee", render: (r) => r.assignee ?? "—" },
              {
                label: "Inspect",
                render: (r) => (
                  <div className="button-row">
                    <button
                      type="button"
                      className="secondary compact"
                      onClick={() => setExplainId(r.id)}
                    >
                      Explain
                    </button>
                    <button
                      type="button"
                      className="secondary compact"
                      onClick={() => setHistoryId(r.id)}
                    >
                      History
                    </button>
                  </div>
                ),
              },
              {
                label: "Actions",
                render: (r) =>
                  r.status === "REVIEW" ? (
                    <div className="button-row">
                      <button
                        type="button"
                        className="secondary compact"
                        disabled={!reviewReason.trim() || cmd.busy}
                        onClick={async () => {
                          await cmd.execute(
                            `${base}/risk-assessments/${r.id}/approve`,
                            { reason: reviewReason.trim() },
                          );
                          assessments.reload();
                        }}
                      >
                        Approve
                      </button>
                      <button
                        type="button"
                        className="danger compact"
                        disabled={!reviewReason.trim() || cmd.busy}
                        onClick={async () => {
                          await cmd.execute(
                            `${base}/risk-assessments/${r.id}/reject`,
                            { reason: reviewReason.trim() },
                          );
                          assessments.reload();
                        }}
                      >
                        Reject
                      </button>
                      {assignee.trim() && (
                        <button
                          type="button"
                          className="secondary compact"
                          disabled={cmd.busy}
                          onClick={async () => {
                            await cmd.execute(
                              `${base}/risk-assessments/${r.id}/assign`,
                              { assignee: assignee.trim() },
                            );
                            assessments.reload();
                          }}
                        >
                          Assign
                        </button>
                      )}
                      <button
                        type="button"
                        className="secondary compact"
                        disabled={!reviewReason.trim() || cmd.busy}
                        onClick={async () => {
                          await cmd.execute(
                            `${base}/risk-assessments/${r.id}/escalate`,
                            { reason: reviewReason.trim() },
                          );
                          assessments.reload();
                        }}
                      >
                        Escalate
                      </button>
                    </div>
                  ) : (
                    r.reason
                  ),
              },
            ]}
          />
        </Panel>
      )}
      {tab === "policy" && (
        <div className="grid two">
          <Panel
            title={`Risk policy (${currency})`}
            subtitle="Active thresholds loaded from risk-engine."
          >
            <Feedback error={policy.error} loading={policy.loading} />
            {policy.data && (
              <div className="detail-list">
                <div>
                  <span>Max amount</span>
                  <strong>{money(policy.data.maxAmountMinor, currency)}</strong>
                </div>
                <div>
                  <span>Review threshold</span>
                  <strong>
                    {money(policy.data.reviewAmountMinor, currency)}
                  </strong>
                </div>
                <div>
                  <span>Velocity limit</span>
                  <strong>{policy.data.velocityLimit} tx</strong>
                </div>
                <div>
                  <span>Window</span>
                  <strong>{policy.data.windowSeconds}s</strong>
                </div>
              </div>
            )}
            <div className="divider" />
            <Form
              onSubmit={savePolicy}
              submit="Save policy"
              busy={cmd.busy}
            >
              <Field label="Maximum amount in minor units">
                <input
                  name="max"
                  type="number"
                  min="1"
                  defaultValue={policy.data?.maxAmountMinor ?? ""}
                  required
                />
              </Field>
              <Field label="Review amount in minor units">
                <input
                  name="review"
                  type="number"
                  min="1"
                  defaultValue={policy.data?.reviewAmountMinor ?? ""}
                  required
                />
              </Field>
              <Field label="Velocity limit">
                <input
                  name="velocity"
                  type="number"
                  min="1"
                  defaultValue={policy.data?.velocityLimit ?? ""}
                  required
                />
              </Field>
              <Field label="Window in seconds">
                <input
                  name="window"
                  type="number"
                  min="1"
                  max="86400"
                  defaultValue={policy.data?.windowSeconds ?? 3600}
                  required
                />
              </Field>
            </Form>
          </Panel>
          <Panel title="Merchant risk tier">
            <Form
              onSubmit={updateTier}
              submit="Update risk tier"
              busy={cmd.busy}
            >
              <Field label="Tier">
                <select name="tier">
                  <option value="LOW">LOW</option>
                  <option value="STANDARD">STANDARD</option>
                  <option value="HIGH">HIGH</option>
                </select>
              </Field>
            </Form>
          </Panel>
        </div>
      )}
      {tab === "rules" && (
        <div className="grid two">
          <Panel title="Configured risk rules">
            <Feedback error={rules.error} loading={rules.loading} />
            <Table
              caption="Risk rules"
              rows={rules.data ?? []}
              rowKey={(r) => r.id}
              columns={[
                { label: "Name", render: (r) => r.name },
                { label: "Dimension", render: (r) => r.dimension },
                {
                  label: "Condition",
                  render: (r) => `${r.operator} ${r.threshold}`,
                },
                { label: "Action", render: (r) => <Status value={r.action} /> },
                { label: "Priority", render: (r) => r.priority },
              ]}
            />
          </Panel>
          <Panel title="Add risk rule">
            <Form onSubmit={createRule} submit="Create rule" busy={cmd.busy}>
              <Field label="Rule name">
                <input name="name" required placeholder="High ticket review" />
              </Field>
              <Field label="Dimension">
                <select name="dimension">
                  <option value="AMOUNT_MINOR">AMOUNT_MINOR</option>
                  <option value="VELOCITY">VELOCITY</option>
                  <option value="CURRENCY">CURRENCY</option>
                </select>
              </Field>
              <div className="inline-fields">
                <Field label="Operator">
                  <select name="operator">
                    <option value="GT">GT</option>
                    <option value="GTE">GTE</option>
                    <option value="EQ">EQ</option>
                  </select>
                </Field>
                <Field label="Threshold">
                  <input name="threshold" required placeholder="50000" />
                </Field>
              </div>
              <div className="inline-fields">
                <Field label="Action">
                  <select name="action">
                    <option value="REVIEW">REVIEW</option>
                    <option value="BLOCK">BLOCK</option>
                    <option value="ALLOW">ALLOW</option>
                  </select>
                </Field>
                <Field label="Priority">
                  <input name="priority" type="number" defaultValue="10" />
                </Field>
              </div>
            </Form>
          </Panel>
        </div>
      )}
      <ModalDialog
        open={Boolean(explainId)}
        title={`Risk decision explanation · ${short(explainId)}`}
        onClose={() => setExplainId("")}
      >
        <Feedback error={explanation.error} loading={explanation.loading} />
        {explanation.data && <JsonBlock value={explanation.data} />}
      </ModalDialog>
      <ModalDialog
        open={Boolean(historyId)}
        title={`Risk assessment history · ${short(historyId)}`}
        onClose={() => setHistoryId("")}
      >
        <Feedback error={history.error} loading={history.loading} />
        {history.data && <JsonBlock value={history.data} />}
      </ModalDialog>
    </>
  );
}
