import { useState, type FormEvent } from "react";
import { date, short, useCommands, useResource } from "../../../../shared/api";
import { useDocumentTitle } from "../../../../shared/router";
import {
  Feedback,
  Field,
  Form,
  PageHeading,
  Panel,
  Status,
  Table,
  Tabs,
} from "../../../../shared/ui";
import type { ApprovalRequest, KycRule, Operator } from "../../../../shared/types";
import type { OpsCredentials } from "../auth/OpsLoginPage";

export function OperatorsPage({
  credentials,
}: {
  credentials: OpsCredentials;
}) {
  useDocumentTitle("Governance & RBAC | Operations Portal · Meridian Pay");
  const [tab, setTab] = useState("operators");
  const operators = useResource<Operator[]>("/ops/v1/operators", credentials);
  const approvals = useResource<ApprovalRequest[]>(
    "/ops/v1/approvals",
    credentials,
  );
  const kycRules = useResource<KycRule[]>("/ops/v1/kyc-rules", credentials);
  const cmd = useCommands(credentials);
  const [reason, setReason] = useState("");

  async function createOperator(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const f = Object.fromEntries(new FormData(e.currentTarget).entries()) as Record<
      string,
      string
    >;
    const res = await cmd.execute("/ops/v1/operators", {
      email: f.email,
      displayName: f.displayName,
      password: f.password,
      role: f.role,
    });
    if (res) {
      operators.reload();
      e.currentTarget.reset();
    }
  }

  async function saveKycRule(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const f = Object.fromEntries(new FormData(e.currentTarget).entries()) as Record<
      string,
      string
    >;
    const docs = f.documents
      .split(",")
      .map((s) => s.trim())
      .filter(Boolean);
    const res = await cmd.execute(
      "/ops/v1/kyc-rules/" + encodeURIComponent(f.country.toUpperCase()),
      { requiredDocuments: docs },
      "PUT",
    );
    if (res) {
      kycRules.reload();
      e.currentTarget.reset();
    }
  }

  return (
    <>
      <PageHeading
        title="Governance & RBAC"
        description="Manage operator accounts, 4-eyes approval requests, and country-specific KYC document rules."
        action={
          <button
            type="button"
            className="secondary compact"
            onClick={() => {
              operators.reload();
              approvals.reload();
              kycRules.reload();
            }}
          >
            Refresh
          </button>
        }
      />
      <Feedback error={cmd.error} message={cmd.message} />
      <Tabs
        label="Governance sections"
        active={tab}
        onChange={setTab}
        tabs={[
          { id: "operators", label: "Operators" },
          { id: "approvals", label: "4-Eyes Approvals" },
          { id: "kyc-rules", label: "Country KYC Rules" },
        ]}
      />
      {tab === "operators" && (
        <div className="grid two">
          <Panel title="Operator accounts">
            <Feedback error={operators.error} loading={operators.loading} />
            <Table
              caption="Operators"
              rows={operators.data ?? []}
              rowKey={(o) => o.id}
              columns={[
                {
                  label: "Operator",
                  render: (o) => (
                    <>
                      <strong>{o.displayName}</strong>
                      <div className="muted">{o.email}</div>
                    </>
                  ),
                },
                {
                  label: "Role",
                  render: (o) => (
                    <select
                      aria-label={`Role for ${o.email}`}
                      value={o.role}
                      disabled={cmd.busy}
                      onChange={async (e) => {
                        await cmd.execute(
                          `/ops/v1/operators/${o.id}/role`,
                          { role: e.target.value },
                          "PATCH",
                        );
                        operators.reload();
                      }}
                    >
                      {[
                        "SUPER_ADMIN",
                        "RISK_ANALYST",
                        "FINANCE_OPS",
                        "SUPPORT_READ_ONLY",
                      ].map((r) => (
                        <option key={r}>{r}</option>
                      ))}
                    </select>
                  ),
                },
                {
                  label: "Status",
                  render: (o) => (
                    <Status value={o.active ? "ACTIVE" : "DISABLED"} />
                  ),
                },
              ]}
            />
          </Panel>
          <Panel title="Create operator">
            <Form
              onSubmit={createOperator}
              submit="Create operator"
              busy={cmd.busy}
            >
              <Field label="Email">
                <input name="email" type="email" required />
              </Field>
              <Field label="Display name">
                <input name="displayName" required />
              </Field>
              <Field label="Initial password">
                <input name="password" type="password" minLength={8} required />
              </Field>
              <Field label="Role">
                <select name="role">
                  <option>SUPER_ADMIN</option>
                  <option>RISK_ANALYST</option>
                  <option>FINANCE_OPS</option>
                  <option>SUPPORT_READ_ONLY</option>
                </select>
              </Field>
            </Form>
          </Panel>
        </div>
      )}
      {tab === "approvals" && (
        <Panel title="4-eyes approval queue">
          <Feedback error={approvals.error} loading={approvals.loading} />
          <Field label="Decision reason">
            <input
              value={reason}
              onChange={(e) => setReason(e.target.value)}
              placeholder="Optional reason for approval or rejection"
            />
          </Field>
          <div className="divider" />
          <Table
            caption="Approval requests"
            rows={approvals.data ?? []}
            rowKey={(a) => a.id}
            columns={[
              { label: "ID", render: (a) => short(a.id) },
              { label: "Action", render: (a) => a.action },
              {
                label: "Target",
                render: (a) => `${a.targetType}:${a.targetId}`,
              },
              { label: "Requested by", render: (a) => a.requestedBy },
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
                            `/ops/v1/approvals/${a.id}/approve`,
                            { reason: reason.trim() || "Approved" },
                          );
                          approvals.reload();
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
                            `/ops/v1/approvals/${a.id}/reject`,
                            { reason: reason.trim() || "Rejected" },
                          );
                          approvals.reload();
                        }}
                      >
                        Reject
                      </button>
                    </div>
                  ) : (
                    a.decidedBy ?? "—"
                  ),
              },
            ]}
          />
        </Panel>
      )}
      {tab === "kyc-rules" && (
        <div className="grid two">
          <Panel title="Configured country rules">
            <Feedback error={kycRules.error} loading={kycRules.loading} />
            <Table
              caption="Country KYC rules"
              rows={kycRules.data ?? []}
              rowKey={(r) => r.country}
              columns={[
                { label: "Country", render: (r) => <strong>{r.country}</strong> },
                {
                  label: "Required documents",
                  render: (r) => r.requiredDocuments.join(", "),
                },
              ]}
            />
          </Panel>
          <Panel title="Update country KYC rule">
            <Form onSubmit={saveKycRule} submit="Save rule" busy={cmd.busy}>
              <Field label="Country code">
                <input
                  name="country"
                  required
                  minLength={2}
                  maxLength={2}
                  placeholder="US"
                />
              </Field>
              <Field
                label="Required documents"
                hint="Comma-separated document types (e.g. BUSINESS_REGISTRATION,TAX_ID,DIRECTOR_ID)"
              >
                <input
                  name="documents"
                  required
                  placeholder="BUSINESS_REGISTRATION,TAX_ID"
                />
              </Field>
            </Form>
          </Panel>
        </div>
      )}
    </>
  );
}
