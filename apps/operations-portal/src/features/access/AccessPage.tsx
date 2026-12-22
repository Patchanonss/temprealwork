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
  Code,
  Feedback,
  Field,
  Form,
  PageHeading,
  Panel,
  Status,
  Table,
} from "../../../../shared/ui";
import type { ActiveSession, ApiKey, Member } from "../../../../shared/types";
import type { OpsCredentials } from "../auth/OpsLoginPage";

export function AccessPage({
  credentials,
  merchantId,
}: {
  credentials: OpsCredentials;
  merchantId: string;
}) {
  useDocumentTitle(`${merchantId} · Access | Operations Portal · Meridian Pay`);
  const base = opsPath(merchantId);
  const keys = useResource<ApiKey[]>(base + "/api-keys", credentials);
  const members = useResource<Member[]>(base + "/members", credentials);
  const sessions = useResource<ActiveSession[]>(
    base + "/sessions",
    credentials,
  );
  const cmd = useCommands(credentials);
  const [secret, setSecret] = useState("");
  const [challenge, setChallenge] = useState("");

  function reloadAll() {
    keys.reload();
    members.reload();
    sessions.reload();
  }

  async function issueKey(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const f = Object.fromEntries(new FormData(e.currentTarget).entries()) as Record<
      string,
      string
    >;
    const result = await cmd.execute<{ token?: string }>(base + "/api-keys", {
      name: f.name,
      role: f.role,
    });
    if (result?.token) setSecret(result.token);
    keys.reload();
    e.currentTarget.reset();
  }

  async function inviteMember(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const f = Object.fromEntries(new FormData(e.currentTarget).entries()) as Record<
      string,
      string
    >;
    const result = await cmd.execute<{ challengeToken?: string }>(
      base + "/members",
      {
        email: f.email,
        displayName: f.name,
        role: f.role,
      },
    );
    if (result?.challengeToken) setChallenge(result.challengeToken);
    members.reload();
    e.currentTarget.reset();
  }

  return (
    <>
      <PageHeading
        title="Access, API keys & sessions"
        description={`Issue and rotate API keys, manage merchant members, and revoke active sessions for ${merchantId}.`}
        breadcrumbs={[
          { label: "Directory", to: "/directory" },
          {
            label: merchantId,
            to: `/merchants/${encodeURIComponent(merchantId)}/overview`,
          },
          { label: "Access" },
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
      <Feedback error={cmd.error} message={cmd.message} />
      <div className="stack">
        <div className="grid two">
          <Panel
            title="Issue API key"
            subtitle="The token is displayed once after creation or rotation."
          >
            <Form submit="Issue key" busy={cmd.busy} onSubmit={issueKey}>
              <Field label="Key name">
                <input name="name" required />
              </Field>
              <Field label="Role">
                <select name="role">
                  <option>ADMIN</option>
                  <option>PAYMENTS</option>
                  <option>READ_ONLY</option>
                </select>
              </Field>
            </Form>
            {secret && (
              <>
                <Code value={secret} />
                <button
                  type="button"
                  className="secondary compact"
                  onClick={() => setSecret("")}
                >
                  Dismiss key
                </button>
              </>
            )}
          </Panel>
          <Panel
            title="Invite member"
            subtitle="The challenge token is displayed once."
          >
            <Form
              submit="Invite member"
              busy={cmd.busy}
              onSubmit={inviteMember}
            >
              <Field label="Email">
                <input name="email" type="email" required />
              </Field>
              <Field label="Display name">
                <input name="name" required />
              </Field>
              <Field label="Role">
                <select name="role">
                  <option>ADMIN</option>
                  <option>PAYMENTS</option>
                  <option>READ_ONLY</option>
                </select>
              </Field>
            </Form>
            {challenge && (
              <>
                <Code value={challenge} />
                <button
                  type="button"
                  className="secondary compact"
                  onClick={() => setChallenge("")}
                >
                  Dismiss challenge
                </button>
              </>
            )}
          </Panel>
        </div>
        <Panel title="API keys">
          <Feedback error={keys.error} loading={keys.loading} />
          <Table
            caption="Merchant API keys"
            rows={keys.data ?? []}
            rowKey={(k) => k.id}
            columns={[
              { label: "Name", render: (k) => k.name },
              { label: "Role", render: (k) => k.role },
              { label: "Created", render: (k) => date(k.createdAt) },
              {
                label: "Status",
                render: (k) => (
                  <Status value={k.revokedAt ? "REVOKED" : "ACTIVE"} />
                ),
              },
              {
                label: "Action",
                render: (k) =>
                  !k.revokedAt ? (
                    <div className="button-row">
                      <button
                        type="button"
                        className="secondary compact"
                        disabled={cmd.busy}
                        onClick={async () => {
                          const res = await cmd.execute<{ token?: string }>(
                            `${base}/api-keys/${k.id}/rotate`,
                            {},
                          );
                          if (res?.token) setSecret(res.token);
                          keys.reload();
                        }}
                      >
                        Rotate
                      </button>
                      <button
                        type="button"
                        className="danger compact"
                        disabled={cmd.busy}
                        onClick={async () => {
                          await cmd.execute(
                            `${base}/api-keys/${k.id}`,
                            undefined,
                            "DELETE",
                          );
                          keys.reload();
                        }}
                      >
                        Revoke
                      </button>
                    </div>
                  ) : null,
              },
            ]}
          />
        </Panel>
        <Panel title="Members">
          <Feedback error={members.error} loading={members.loading} />
          <Table
            caption="Merchant members"
            rows={members.data ?? []}
            rowKey={(m) => m.id}
            columns={[
              {
                label: "User",
                render: (m) => (
                  <>
                    {m.displayName}
                    <div className="muted">{m.email}</div>
                  </>
                ),
              },
              { label: "Status", render: (m) => <Status value={m.status} /> },
              {
                label: "Role",
                render: (m) => (
                  <select
                    aria-label={"Role for " + m.email}
                    value={m.role}
                    disabled={m.status === "REVOKED" || cmd.busy}
                    onChange={async (e) => {
                      await cmd.execute(
                        `${base}/members/${m.id}/role`,
                        { role: e.target.value },
                        "PATCH",
                      );
                      members.reload();
                    }}
                  >
                    <option>ADMIN</option>
                    <option>PAYMENTS</option>
                    <option>READ_ONLY</option>
                  </select>
                ),
              },
              {
                label: "Action",
                render: (m) =>
                  m.status !== "REVOKED" ? (
                    <div className="button-row">
                      <button
                        type="button"
                        className="secondary compact"
                        disabled={cmd.busy}
                        onClick={async () => {
                          const result = await cmd.execute<{
                            challengeToken?: string;
                          }>(
                            `${base}/members/${m.id}/${
                              m.status === "INVITED"
                                ? "invite-challenges"
                                : "login-challenges"
                            }`,
                          );
                          if (result?.challengeToken)
                            setChallenge(result.challengeToken);
                        }}
                      >
                        Issue challenge
                      </button>
                      <button
                        type="button"
                        className="danger compact"
                        disabled={cmd.busy}
                        onClick={async () => {
                          await cmd.execute(
                            `${base}/members/${m.id}`,
                            undefined,
                            "DELETE",
                          );
                          members.reload();
                        }}
                      >
                        Revoke
                      </button>
                    </div>
                  ) : null,
              },
            ]}
          />
        </Panel>
        <Panel
          title="Active sessions"
          subtitle="Inspect and immediately revoke active merchant member sessions."
        >
          <Feedback error={sessions.error} loading={sessions.loading} />
          <Table
            caption="Active member sessions"
            rows={sessions.data ?? []}
            rowKey={(s) => s.id}
            columns={[
              { label: "Session ID", render: (s) => short(s.id) },
              { label: "Member", render: (s) => s.email ?? short(s.memberId) },
              { label: "Role", render: (s) => s.role ?? "—" },
              { label: "Created", render: (s) => date(s.createdAt) },
              { label: "Expires", render: (s) => date(s.expiresAt) },
              {
                label: "Action",
                render: (s) => (
                  <button
                    type="button"
                    className="danger compact"
                    disabled={cmd.busy}
                    onClick={async () => {
                      await cmd.execute(
                        `${base}/sessions/${s.id}`,
                        undefined,
                        "DELETE",
                      );
                      sessions.reload();
                    }}
                  >
                    Revoke
                  </button>
                ),
              },
            ]}
          />
        </Panel>
      </div>
    </>
  );
}
