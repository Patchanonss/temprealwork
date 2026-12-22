import { date, money, short, useResource } from "../../../../shared/api";
import { Link, useDocumentTitle } from "../../../../shared/router";
import {
  Feedback,
  PageHeading,
  Panel,
  Status,
  Table,
} from "../../../../shared/ui";
import type { DisputeDeadlineItem } from "../../../../shared/types";
import type { OpsCredentials } from "../auth/OpsLoginPage";

export function DisputeDeadlinesPage({
  credentials,
}: {
  credentials: OpsCredentials;
}) {
  useDocumentTitle("Dispute deadline queue | Operations Portal · Meridian Pay");
  const queue = useResource<DisputeDeadlineItem[]>(
    "/ops/v1/disputes/deadline-queue",
    credentials,
  );

  return (
    <>
      <PageHeading
        title="Dispute deadline queue"
        description="Cross-merchant chargebacks ordered by evidence submission deadline."
        action={
          <button
            type="button"
            className="secondary compact"
            onClick={queue.reload}
          >
            Refresh
          </button>
        }
      />
      <Panel title="Upcoming & overdue deadlines">
        <Feedback error={queue.error} loading={queue.loading} />
        <Table
          caption="Dispute deadline queue"
          rows={queue.data ?? []}
          rowKey={(d) => d.id}
          columns={[
            {
              label: "Merchant",
              render: (d) => (
                <Link
                  to={`/merchants/${encodeURIComponent(d.merchantId)}/disputes`}
                  className="inline-link"
                >
                  {d.merchantId}
                </Link>
              ),
            },
            {
              label: "Payment",
              render: (d) => (
                <Link
                  to={`/merchants/${encodeURIComponent(d.merchantId)}/payments/${encodeURIComponent(d.paymentId)}`}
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
            { label: "Status", render: (d) => <Status value={d.status} /> },
            { label: "Deadline", render: (d) => date(d.deadline) },
          ]}
        />
      </Panel>
    </>
  );
}
