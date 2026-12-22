import { useState } from "react";
import {
  date,
  merchantPath,
  money,
  period,
  query,
  short,
  useResource,
} from "../../../../shared/api";
import { Link, useDocumentTitle } from "../../../../shared/router";
import {
  Feedback,
  Metric,
  PageHeading,
  Panel,
  Status,
  Table,
} from "../../../../shared/ui";
import type {
  Activity,
  ActivitySummary,
  Balance,
  ExtendedBalance,
  Statement,
} from "../../../../shared/types";
import type { MerchantCredentials } from "../auth/LoginPage";

export function OverviewPage({
  credentials,
  currency,
}: {
  credentials: MerchantCredentials;
  currency: string;
}) {
  useDocumentTitle("Overview | Merchant Portal · Meridian Pay");
  const base = merchantPath(credentials.merchantId);
  const [range, setRange] = useState(() => period(30));

  const balance = useResource<Balance>(
    base + "/balances/" + currency,
    credentials,
  );
  const extended = useResource<ExtendedBalance>(
    base + "/balances/" + currency + "/extended",
    credentials,
  );
  const statement = useResource<Statement>(
    base + "/reports/statement?" + query({ currency, ...range, limit: "10" }),
    credentials,
  );
  const summary = useResource<ActivitySummary>(
    base + "/reports/activity-summary?" + query({ currency }),
    credentials,
  );

  const reload = () => {
    balance.reload();
    extended.reload();
    summary.reload();
    setRange(period(30));
  };

  return (
    <>
      <PageHeading
        title="Overview"
        description="Current merchant balances, reserves, and recent posted activity."
        action={
          <button
            type="button"
            className="secondary compact"
            onClick={reload}
          >
            Refresh
          </button>
        }
      />
      <Feedback error={balance.error} loading={balance.loading} />
      <div className="grid metrics">
        <Metric
          label="Available funds"
          value={money(balance.data?.availableMinor, currency)}
          detail="Ready for payout"
        />
        <Metric
          label="Pending funds"
          value={money(balance.data?.pendingMinor, currency)}
          detail="Awaiting settlement"
        />
        <Metric
          label="Reserved funds"
          value={money(balance.data?.reservedMinor, currency)}
          detail={
            extended.data
              ? `Rolling ${money(extended.data.rollingReserveMinor, currency)} · Holds ${money(extended.data.manualHoldMinor, currency)}`
              : "Outstanding movements"
          }
        />
        <Metric
          label="Dispute debt"
          value={money(balance.data?.outstandingDisputeDebtMinor, currency)}
          detail={
            extended.data
              ? `Net available: ${money(extended.data.netAvailableMinor, currency)}`
              : "Outstanding receivable"
          }
        />
      </div>
      <Panel
        title="Posted activity"
        subtitle="Posted financial journal activity · Last 30 days"
        action={
          <Link to="/statements" className="secondary compact">
            Full statements
          </Link>
        }
      >
        <Feedback error={statement.error} loading={statement.loading} />
        <Table
          caption="Recent posted activity"
          rows={statement.data?.items.slice().reverse() ?? []}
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
      {summary.data && summary.data.byType && (
        <Panel
          title="Activity summary projection"
          subtitle="Kafka read-model summary from reporting service"
        >
          <div className="detail-list">
            {Object.entries(summary.data.byType).map(([type, stats]) => (
              <div key={type}>
                <span>{type}</span>
                <strong>
                  {stats.count} events · {money(stats.amountMinor, currency)}
                </strong>
              </div>
            ))}
          </div>
        </Panel>
      )}
    </>
  );
}
