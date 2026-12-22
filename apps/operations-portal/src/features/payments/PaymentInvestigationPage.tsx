import { useMemo, useState } from "react";
import {
  date,
  isUuid,
  money,
  opsPath,
  short,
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
  PageHeading,
  Panel,
  Status,
  Table,
} from "../../../../shared/ui";
import type { Payment } from "../../../../shared/types";
import type { OpsCredentials } from "../auth/OpsLoginPage";

export function PaymentInvestigationPage({
  credentials,
  merchantId,
  paymentId,
}: {
  credentials: OpsCredentials;
  merchantId: string;
  paymentId?: string;
}) {
  useDocumentTitle(
    paymentId
      ? `Investigate payment ${short(paymentId)} | Operations Portal · Meridian Pay`
      : `${merchantId} · Payments | Operations Portal · Meridian Pay`,
  );
  const navigate = useNavigate();
  const base = opsPath(merchantId);
  const [statusFilter, setStatusFilter] = useState("");
  const [lookupInput, setLookupInput] = useState(paymentId ?? "");

  const payments = useResource<Payment[]>(
    base + "/payments" + (statusFilter ? "?status=" + statusFilter : ""),
    credentials,
  );

  const matchedPayment = useMemo(() => {
    if (!paymentId || !payments.data) return undefined;
    return payments.data.find((p) => p.id === paymentId);
  }, [paymentId, payments.data]);

  const referenceMissing =
    Boolean(paymentId) &&
    !payments.loading &&
    !payments.error &&
    payments.data !== undefined &&
    !matchedPayment;

  const isForbidden = payments.errorStatus === 403 || payments.errorStatus === 401;

  return (
    <>
      <PageHeading
        title={paymentId ? "Payment investigation" : "Merchant payments"}
        description={
          paymentId
            ? `Inspecting payment reference for ${merchantId}.`
            : `Browse and investigate payments for ${merchantId}.`
        }
        breadcrumbs={[
          { label: "Directory", to: "/directory" },
          {
            label: merchantId,
            to: `/merchants/${encodeURIComponent(merchantId)}/overview`,
          },
          ...(paymentId
            ? [
                {
                  label: "Payments",
                  to: `/merchants/${encodeURIComponent(merchantId)}/payments`,
                },
                { label: short(paymentId) },
              ]
            : [{ label: "Payments" }]),
        ]}
        action={
          <div className="button-row">
            <Link
              to={`/merchants/${encodeURIComponent(merchantId)}/reconciliation`}
              className="secondary compact"
            >
              Reconciliation
            </Link>
            <button
              type="button"
              className="secondary compact"
              onClick={payments.reload}
            >
              Refresh
            </button>
          </div>
        }
      />
      {isForbidden ? (
        <Panel title="Access denied">
          <Feedback error="You do not have permission to inspect payments for this merchant." />
        </Panel>
      ) : (
        <Feedback error={payments.error} loading={payments.loading} />
      )}

      {paymentId && (
        <Panel
          title="Investigated payment"
          subtitle="Linked from reconciliation or direct URL"
          action={
            <Link
              to={`/merchants/${encodeURIComponent(merchantId)}/payments`}
              className="secondary compact"
            >
              Clear selection
            </Link>
          }
        >
          {matchedPayment ? (
            <>
              <Code value={matchedPayment.id} />
              <div className="detail-list">
                <div>
                  <span>Status</span>
                  <Status value={matchedPayment.status} />
                </div>
                <div>
                  <span>Scenario</span>
                  <strong>{matchedPayment.scenario}</strong>
                </div>
                <div>
                  <span>Amount</span>
                  <strong>
                    {money(matchedPayment.amountMinor, matchedPayment.currency)}
                  </strong>
                </div>
                <div>
                  <span>Authorized</span>
                  <strong>
                    {money(
                      matchedPayment.authorizedMinor,
                      matchedPayment.currency,
                    )}
                  </strong>
                </div>
                <div>
                  <span>Captured</span>
                  <strong>
                    {money(
                      matchedPayment.capturedMinor,
                      matchedPayment.currency,
                    )}
                  </strong>
                </div>
                {matchedPayment.createdAt && (
                  <div>
                    <span>Created</span>
                    <strong>{date(matchedPayment.createdAt)}</strong>
                  </div>
                )}
              </div>
            </>
          ) : referenceMissing ? (
            <div className="feedback error" role="alert">
              <strong>Payment reference not found:</strong>{" "}
              <code>{paymentId}</code>
              {!isUuid(paymentId)
                ? " is not a recognized Meridian payment UUID (it may be an unfamiliar external provider reference)."
                : " does not match any payment for this merchant."}
            </div>
          ) : null}
        </Panel>
      )}

      <Panel
        title="Payment lookup & list"
        action={
          <div className="button-row">
            <select
              aria-label="Filter payment status"
              value={statusFilter}
              onChange={(e) => setStatusFilter(e.target.value)}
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
          </div>
        }
      >
        <div className="filter-bar">
          <Field label="Open by payment ID">
            <input
              value={lookupInput}
              onChange={(e) => setLookupInput(e.target.value)}
              placeholder="Paste payment UUID"
            />
          </Field>
          <button
            type="button"
            className="secondary"
            disabled={!lookupInput.trim()}
            onClick={() =>
              navigate(
                `/merchants/${encodeURIComponent(merchantId)}/payments/${encodeURIComponent(lookupInput.trim())}`,
              )
            }
          >
            Inspect payment
          </button>
        </div>
        <Table
          caption="Merchant payments"
          rows={payments.data ?? []}
          rowKey={(p) => p.id}
          onSelect={(p) =>
            navigate(
              `/merchants/${encodeURIComponent(merchantId)}/payments/${encodeURIComponent(p.id)}`,
            )
          }
          columns={[
            {
              label: "Payment ID",
              render: (p) => (
                <Link
                  to={`/merchants/${encodeURIComponent(merchantId)}/payments/${encodeURIComponent(p.id)}`}
                  className="inline-link id-text"
                  onClick={(e) => e.stopPropagation()}
                >
                  {short(p.id)}
                </Link>
              ),
            },
            {
              label: "Amount",
              render: (p) => money(p.amountMinor, p.currency),
            },
            {
              label: "Authorized",
              render: (p) => money(p.authorizedMinor, p.currency),
            },
            {
              label: "Captured",
              render: (p) => money(p.capturedMinor, p.currency),
            },
            { label: "Status", render: (p) => <Status value={p.status} /> },
          ]}
        />
      </Panel>
    </>
  );
}
