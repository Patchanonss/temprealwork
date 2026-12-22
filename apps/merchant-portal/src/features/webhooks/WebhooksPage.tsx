import { useState, type FormEvent } from "react";
import {
  date,
  merchantPath,
  query,
  short,
  useCommands,
  useResource,
} from "../../../../shared/api";
import { useDocumentTitle } from "../../../../shared/router";
import {
  Code,
  Feedback,
  Field,
  Form,
  PageHeading,
  Panel,
  Status,
  Table,
} from "../../../../shared/ui";
import type {
  Delivery,
  DeliveryAttempt,
  Subscription,
} from "../../../../shared/types";
import type { MerchantCredentials } from "../auth/LoginPage";

export function WebhooksPage({
  credentials,
}: {
  credentials: MerchantCredentials;
}) {
  useDocumentTitle("Webhooks | Merchant Portal · Meridian Pay");
  const base = merchantPath(credentials.merchantId) + "/webhook-subscriptions";
  const subscriptions = useResource<Subscription[]>(base, credentials);

  const [name, setName] = useState("");
  const [url, setURL] = useState(
    "http://127.0.0.1:8084/simulator/webhooks/" +
      credentials.merchantId +
      "/success",
  );
  const [events, setEvents] = useState("payment.captured");
  const [secret, setSecret] = useState("");
  const [selected, setSelected] = useState("");
  const [delivery, setDelivery] = useState("");
  const [deliveryStatus, setDeliveryStatus] = useState("");
  const [fromFilter, setFromFilter] = useState("");
  const [toFilter, setToFilter] = useState("");

  const deliveryQuery = query({
    ...(deliveryStatus ? { status: deliveryStatus } : {}),
    ...(fromFilter ? { from: new Date(fromFilter).toISOString() } : {}),
    ...(toFilter ? { to: new Date(toFilter).toISOString() } : {}),
  });

  const deliveries = useResource<Delivery[]>(
    selected
      ? base +
          "/" +
          selected +
          "/deliveries" +
          (deliveryQuery ? "?" + deliveryQuery : "")
      : null,
    credentials,
  );
  const attempts = useResource<DeliveryAttempt[]>(
    selected && delivery
      ? base + "/" + selected + "/deliveries/" + delivery + "/attempts"
      : null,
    credentials,
  );

  const commands = useCommands(credentials);

  async function create(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const s = await commands.execute<Subscription>(base, {
      name,
      url,
      eventTypes: events
        .split(",")
        .map((v) => v.trim())
        .filter(Boolean),
    });
    if (s) {
      setSecret(s.signingSecret ?? "");
      setSelected(s.id);
      subscriptions.reload();
      setName("");
    }
  }

  async function disable(id: string) {
    await commands.execute(base + "/" + id, undefined, "DELETE");
    subscriptions.reload();
    deliveries.reload();
  }

  async function retry(id: string) {
    await commands.execute(
      base + "/" + selected + "/deliveries/" + id + "/retry",
    );
    deliveries.reload();
  }

  return (
    <>
      <PageHeading
        title="Webhooks"
        description="Receive signed financial events, filter deliveries by status or time window, and retry dead-letter deliveries."
        action={
          <button
            type="button"
            className="secondary compact"
            onClick={() => {
              subscriptions.reload();
              deliveries.reload();
              attempts.reload();
            }}
          >
            Refresh
          </button>
        }
      />
      <Feedback error={commands.error} message={commands.message} />
      <div className="grid two">
        <Panel title="New subscription">
          <Form
            onSubmit={create}
            submit="Create subscription"
            busy={commands.busy}
          >
            <Field label="Name">
              <input
                required
                value={name}
                onChange={(e) => setName(e.target.value)}
                placeholder="Payment events"
              />
            </Field>
            <Field
              label="Target URL"
              hint="Use the local simulator or another configured webhook origin."
            >
              <input
                required
                type="url"
                value={url}
                onChange={(e) => setURL(e.target.value)}
              />
            </Field>
            <Field
              label="Event types"
              hint="Comma-separated event names, or * for all financial events."
            >
              <input
                required
                value={events}
                onChange={(e) => setEvents(e.target.value)}
              />
            </Field>
          </Form>
          {secret && (
            <>
              <div className="divider" />
              <p className="muted">Signing secret · displayed once</p>
              <Code value={secret} />
              <button
                type="button"
                className="secondary compact"
                onClick={() => setSecret("")}
              >
                Dismiss secret
              </button>
            </>
          )}
        </Panel>
        <Panel title="Subscriptions">
          <Feedback error={subscriptions.error} />
          <Table
            caption="Webhook subscriptions"
            rows={subscriptions.data ?? []}
            rowKey={(r) => r.id}
            onSelect={(r) => {
              setSelected(r.id);
              setDelivery("");
            }}
            columns={[
              { label: "Name", render: (r) => r.name },
              { label: "Events", render: (r) => r.eventTypes.join(", ") },
              {
                label: "Status",
                render: (r) => (
                  <Status value={r.active ? "ACTIVE" : "DISABLED"} />
                ),
              },
              {
                label: "Action",
                render: (r) =>
                  r.active ? (
                    <button
                      type="button"
                      className="danger compact"
                      onClick={(e) => {
                        e.stopPropagation();
                        disable(r.id);
                      }}
                    >
                      Disable
                    </button>
                  ) : null,
              },
            ]}
          />
        </Panel>
      </div>
      {selected && (
        <div className="stack">
          <Panel
            title="Delivery history"
            subtitle="Filter deliveries by status or bounded time window."
            action={
              <button
                type="button"
                className="secondary compact"
                onClick={deliveries.reload}
              >
                Refresh
              </button>
            }
          >
            <div className="filter-bar">
              <Field label="Delivery status">
                <select
                  aria-label="Filter delivery status"
                  value={deliveryStatus}
                  onChange={(e) => setDeliveryStatus(e.target.value)}
                >
                  <option value="">All statuses</option>
                  {["PENDING", "DELIVERED", "RETRYING", "DEAD"].map((s) => (
                    <option key={s}>{s}</option>
                  ))}
                </select>
              </Field>
              <Field label="From">
                <input
                  type="datetime-local"
                  value={fromFilter}
                  onChange={(e) => setFromFilter(e.target.value)}
                />
              </Field>
              <Field label="To">
                <input
                  type="datetime-local"
                  value={toFilter}
                  onChange={(e) => setToFilter(e.target.value)}
                />
              </Field>
            </div>
            <Feedback error={deliveries.error} loading={deliveries.loading} />
            <Table
              caption="Webhook deliveries"
              rows={deliveries.data ?? []}
              rowKey={(r) => r.id}
              onSelect={(r) => setDelivery(r.id)}
              columns={[
                { label: "Event", render: (r) => r.eventType },
                {
                  label: "ID",
                  render: (r) => (
                    <span title={r.eventId}>{short(r.eventId)}</span>
                  ),
                },
                { label: "Status", render: (r) => <Status value={r.status} /> },
                { label: "Attempts", render: (r) => r.attemptCount },
                { label: "HTTP", render: (r) => r.lastStatusCode ?? "—" },
                {
                  label: "Action",
                  render: (r) =>
                    r.status === "DEAD" ? (
                      <button
                        type="button"
                        className="secondary compact"
                        onClick={(e) => {
                          e.stopPropagation();
                          retry(r.id);
                        }}
                      >
                        Retry
                      </button>
                    ) : null,
                },
              ]}
            />
          </Panel>
          {delivery && (
            <Panel title="Attempt details">
              <Table
                caption="Delivery attempts"
                rows={attempts.data ?? []}
                rowKey={(r) => String(r.attemptNumber)}
                columns={[
                  { label: "Attempt", render: (r) => r.attemptNumber },
                  { label: "Started", render: (r) => date(r.startedAt) },
                  { label: "Outcome", render: (r) => r.outcome ?? "In flight" },
                  { label: "HTTP", render: (r) => r.statusCode ?? "—" },
                  { label: "Error", render: (r) => r.error ?? "—" },
                ]}
              />
            </Panel>
          )}
        </div>
      )}
    </>
  );
}
