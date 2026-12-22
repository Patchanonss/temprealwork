import { useState, type FormEvent } from "react";
import {
  date,
  opsPath,
  short,
  useCommands,
  useResource,
} from "../../../../shared/api";
import { useDocumentTitle } from "../../../../shared/router";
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
import type { KycDocument, KycStatus } from "../../../../shared/types";
import type { OpsCredentials } from "../auth/OpsLoginPage";

export function KycPage({
  credentials,
  merchantId,
}: {
  credentials: OpsCredentials;
  merchantId: string;
}) {
  useDocumentTitle(`${merchantId} · KYC | Operations Portal · Meridian Pay`);
  const base = opsPath(merchantId) + "/kyc";
  const status = useResource<KycStatus>(base + "/status", credentials);
  const documents = useResource<KycDocument[]>(base + "/documents", credentials);
  const cmd = useCommands(credentials);
  const [reviewReason, setReviewReason] = useState("");

  async function submitDocument(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const f = Object.fromEntries(new FormData(e.currentTarget).entries()) as Record<
      string,
      string
    >;
    const res = await cmd.execute(base + "/documents", {
      documentType: f.documentType,
      reference: f.reference,
    });
    if (res) {
      status.reload();
      documents.reload();
      e.currentTarget.reset();
    }
  }

  async function decide(documentId: string, action: "verify" | "reject") {
    const res = await cmd.execute(
      `${base}/documents/${documentId}/${action}`,
      { reason: reviewReason.trim() || (action === "verify" ? "Verified" : "Rejected") },
    );
    if (res !== undefined) {
      status.reload();
      documents.reload();
    }
  }

  return (
    <>
      <PageHeading
        title="KYC & onboarding verification"
        description={`Verify required country documents for ${merchantId}.`}
        breadcrumbs={[
          { label: "Directory", to: "/directory" },
          {
            label: merchantId,
            to: `/merchants/${encodeURIComponent(merchantId)}/overview`,
          },
          { label: "KYC" },
        ]}
        action={
          <button
            type="button"
            className="secondary compact"
            onClick={() => {
              status.reload();
              documents.reload();
            }}
          >
            Refresh
          </button>
        }
      />
      <Feedback
        error={status.error || documents.error || cmd.error}
        message={cmd.message}
        loading={status.loading}
      />
      {status.data && (
        <div className="grid metrics">
          <Metric
            label="KYC status"
            value={<Status value={status.data.status} />}
          />
          <Metric label="Country" value={status.data.country} />
          <Metric
            label="Verified"
            value={status.data.verifiedDocuments.length}
            detail={status.data.verifiedDocuments.join(", ") || "None"}
          />
          <Metric
            label="Missing"
            value={status.data.missingDocuments.length}
            detail={status.data.missingDocuments.join(", ") || "Complete"}
          />
        </div>
      )}
      <div className="grid two">
        <Panel title="Submitted KYC documents">
          <Field label="Verification or rejection note">
            <input
              value={reviewReason}
              onChange={(e) => setReviewReason(e.target.value)}
              placeholder="Optional note for verify/reject"
            />
          </Field>
          <div className="divider" />
          <Table
            caption="KYC documents"
            rows={documents.data ?? []}
            rowKey={(d) => d.id}
            columns={[
              { label: "ID", render: (d) => short(d.id) },
              { label: "Type", render: (d) => d.documentType },
              { label: "Reference", render: (d) => d.reference },
              { label: "Status", render: (d) => <Status value={d.status} /> },
              { label: "Submitted", render: (d) => date(d.submittedAt) },
              {
                label: "Review",
                render: (d) =>
                  d.status === "SUBMITTED" || d.status === "PENDING" ? (
                    <div className="button-row">
                      <button
                        type="button"
                        className="secondary compact"
                        disabled={cmd.busy}
                        onClick={() => void decide(d.id, "verify")}
                      >
                        Verify
                      </button>
                      <button
                        type="button"
                        className="danger compact"
                        disabled={cmd.busy}
                        onClick={() => void decide(d.id, "reject")}
                      >
                        Reject
                      </button>
                    </div>
                  ) : (
                    d.reason ?? "—"
                  ),
              },
            ]}
          />
        </Panel>
        <Panel title="Submit KYC document">
          <Form
            onSubmit={submitDocument}
            submit="Submit document"
            busy={cmd.busy}
          >
            <Field label="Document type">
              <input
                name="documentType"
                required
                placeholder="BUSINESS_REGISTRATION"
              />
            </Field>
            <Field label="Document reference">
              <input name="reference" required placeholder="doc-us-001" />
            </Field>
          </Form>
        </Panel>
      </div>
    </>
  );
}
