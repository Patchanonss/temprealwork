import { useState } from "react";
import { useCommands, useResource } from "../../../../shared/api";
import { useDocumentTitle } from "../../../../shared/router";
import {
  Feedback,
  JsonBlock,
  Metric,
  PageHeading,
  Panel,
  Status,
} from "../../../../shared/ui";
import type { OperationalHealth } from "../../../../shared/types";
import type { OpsCredentials } from "../auth/OpsLoginPage";

export function OperationalHealthPage({
  credentials,
}: {
  credentials: OpsCredentials;
}) {
  useDocumentTitle("Operational health | Operations Portal · Meridian Pay");
  const health = useResource<OperationalHealth>(
    "/ops/v1/operational-health",
    credentials,
  );
  const cmd = useCommands(credentials);
  const [expireResult, setExpireResult] = useState<unknown>(null);

  async function expireStale() {
    const res = await cmd.execute("/ops/v1/payments/expire-stale", {});
    if (res !== undefined) {
      setExpireResult(res);
      health.reload();
    }
  }

  return (
    <>
      <PageHeading
        title="Operational health"
        description="Inspect database migration status, durable queue counts, and run platform maintenance."
        action={
          <div className="button-row">
            <button
              type="button"
              className="secondary"
              disabled={cmd.busy}
              onClick={expireStale}
            >
              Expire stale authorizations
            </button>
            <button
              type="button"
              className="secondary"
              onClick={health.reload}
            >
              Refresh
            </button>
          </div>
        }
      />
      <Feedback
        error={health.error || cmd.error}
        message={cmd.message}
        loading={health.loading}
      />
      {health.data && (
        <>
          <div className="grid metrics">
            <Metric
              label="Platform status"
              value={<Status value={health.data.status ?? "UP"} />}
            />
            <Metric
              label="Database"
              value={health.data.database ?? "connected"}
            />
            <Metric
              label="Applied migrations"
              value={health.data.migrations?.applied ?? "—"}
              detail={health.data.migrations?.latest}
            />
            <Metric
              label="Tracked queues"
              value={
                health.data.queues
                  ? Object.keys(health.data.queues).length
                  : "—"
              }
            />
          </div>
          <Panel
            title="Health payload"
            subtitle="Live response from /ops/v1/operational-health"
          >
            <JsonBlock value={health.data} />
          </Panel>
        </>
      )}
      {expireResult !== null && (
        <Panel title="Last stale authorization sweep">
          <JsonBlock value={expireResult} />
        </Panel>
      )}
    </>
  );
}
