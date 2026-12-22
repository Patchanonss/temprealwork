import {
  date,
  money,
  opsPath,
  useCommands,
  useResource,
} from "../../../../shared/api";
import { useDocumentTitle } from "../../../../shared/router";
import {
  Feedback,
  Metric,
  PageHeading,
  Panel,
  Status,
  Table,
} from "../../../../shared/ui";
import type {
  Dashboard,
  Merchant,
  MerchantReview,
} from "../../../../shared/types";
import type { OpsCredentials } from "../auth/OpsLoginPage";

export function MerchantOverviewPage({
  credentials,
  merchantId,
  currency,
}: {
  credentials: OpsCredentials;
  merchantId: string;
  currency: string;
}) {
  useDocumentTitle(`${merchantId} · Overview | Operations Portal · Meridian Pay`);
  const base = opsPath(merchantId);
  const profile = useResource<Merchant>(base, credentials);
  const dashboard = useResource<Dashboard>(
    base + "/reports/dashboard?currency=" + currency,
    credentials,
  );
  const reviews = useResource<MerchantReview[]>(base + "/reviews", credentials);
  const cmd = useCommands(credentials);

  async function lifecycle(action: string) {
    const res = await cmd.execute(base + "/" + action, {});
    if (res !== undefined) {
      profile.reload();
      dashboard.reload();
      reviews.reload();
    }
  }

  return (
    <>
      <PageHeading
        title="Merchant overview"
        description={
          profile.data
            ? `${profile.data.legalName} · ${merchantId} (${profile.data.country})`
            : merchantId
        }
        breadcrumbs={[
          { label: "Directory", to: "/directory" },
          { label: merchantId },
        ]}
        action={<Status value={profile.data?.status ?? "UNKNOWN"} />}
      />
      <Feedback
        error={profile.error || dashboard.error || cmd.error}
        message={cmd.message}
        loading={dashboard.loading}
      />
      <div className="grid metrics">
        <Metric
          label="Available"
          value={money(dashboard.data?.balance.availableMinor, currency)}
        />
        <Metric
          label="Pending"
          value={money(dashboard.data?.balance.pendingMinor, currency)}
        />
        <Metric
          label="Risk reviews"
          value={dashboard.data?.counts.riskReviews ?? "—"}
        />
        <Metric
          label="Open disputes"
          value={dashboard.data?.counts.openDisputes ?? "—"}
          detail={
            dashboard.data
              ? `Overdue: ${dashboard.data.counts.overdueDisputes} · Recon exceptions: ${dashboard.data.counts.reconciliationExceptions}`
              : undefined
          }
        />
      </div>
      <Panel title="Merchant lifecycle">
        <div className="button-row">
          {["submit", "approve", "reject", "suspend", "resume"].map((a) => (
            <button
              type="button"
              key={a}
              className="secondary"
              disabled={cmd.busy}
              onClick={() => void lifecycle(a)}
            >
              {a[0].toUpperCase() + a.slice(1)}
            </button>
          ))}
        </div>
      </Panel>
      <Panel title="Review & onboarding history">
        <Feedback error={reviews.error} loading={reviews.loading} />
        <Table
          caption="Merchant review history"
          rows={reviews.data ?? []}
          rowKey={(r) => r.id}
          columns={[
            { label: "Action", render: (r) => r.action },
            {
              label: "Transition",
              render: (r) => `${r.fromStatus} → ${r.toStatus}`,
            },
            { label: "Actor", render: (r) => r.actor ?? "—" },
            { label: "Reason", render: (r) => r.reason ?? "—" },
            { label: "When", render: (r) => date(r.createdAt) },
          ]}
        />
      </Panel>
    </>
  );
}
