import type { FormEvent } from "react";
import { useCommands, useResource } from "../../../../shared/api";
import { Link, useDocumentTitle, useNavigate } from "../../../../shared/router";
import {
  Feedback,
  Field,
  Form,
  PageHeading,
  Panel,
  Status,
  Table,
} from "../../../../shared/ui";
import type { Merchant } from "../../../../shared/types";
import type { OpsCredentials } from "../auth/OpsLoginPage";

export function DirectoryPage({
  credentials,
}: {
  credentials: OpsCredentials;
}) {
  useDocumentTitle("Merchant directory | Operations Portal · Meridian Pay");
  const navigate = useNavigate();
  const data = useResource<Merchant[]>("/ops/v1/merchants", credentials);
  const cmd = useCommands(credentials);

  async function create(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const f = Object.fromEntries(new FormData(e.currentTarget).entries()) as Record<
      string,
      string
    >;
    const result = await cmd.execute<Merchant>("/ops/v1/merchants", {
      merchantId: f.id,
      legalName: f.name,
      country: f.country.toUpperCase(),
    });
    if (result) {
      data.reload();
      e.currentTarget.reset();
    }
  }

  return (
    <>
      <PageHeading
        title="Merchant directory"
        description="Review merchant accounts and select a workspace."
        action={
          <button
            type="button"
            className="secondary"
            onClick={data.reload}
          >
            Refresh
          </button>
        }
      />
      <div className="grid two">
        <Panel
          title="Merchants"
          subtitle="Select a merchant to manage its operations."
        >
          <Feedback error={data.error} loading={data.loading} />
          <Table
            caption="Merchant directory"
            rows={data.data ?? []}
            rowKey={(m) => m.merchantId}
            onSelect={(m) =>
              navigate(`/merchants/${encodeURIComponent(m.merchantId)}/overview`)
            }
            columns={[
              {
                label: "Business",
                render: (m) => (
                  <>
                    <Link
                      to={`/merchants/${encodeURIComponent(m.merchantId)}/overview`}
                      className="inline-link"
                      onClick={(e) => e.stopPropagation()}
                    >
                      <strong>{m.legalName}</strong>
                    </Link>
                    <div className="muted">{m.merchantId}</div>
                  </>
                ),
              },
              { label: "Country", render: (m) => m.country },
              { label: "Status", render: (m) => <Status value={m.status} /> },
            ]}
          />
        </Panel>
        <Panel
          title="Create merchant"
          subtitle="Start a new business onboarding application."
        >
          <Form onSubmit={create} submit="Create merchant" busy={cmd.busy}>
            <Field label="Merchant ID">
              <input name="id" required pattern="[A-Za-z0-9_-]{1,100}" />
            </Field>
            <Field label="Legal business name">
              <input name="name" required maxLength={200} />
            </Field>
            <Field label="Country code">
              <input
                name="country"
                required
                minLength={2}
                maxLength={2}
                placeholder="US"
              />
            </Field>
            <Feedback error={cmd.error} message={cmd.message} />
          </Form>
        </Panel>
      </div>
    </>
  );
}
