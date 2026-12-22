import { useState, type FormEvent } from "react";
import { request, type Credentials } from "../../../../shared/api";
import { Feedback, Field, Form, LoginLayout } from "../../../../shared/ui";

export type OpsCredentials = Exclude<Credentials, { token: string }>;

export function OpsLoginPage({
  onLogin,
}: {
  onLogin: (credentials: OpsCredentials) => void;
}) {
  const [mode, setMode] = useState<"secret" | "operator">("secret");
  const [secret, setSecret] = useState("");
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");

  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    setBusy(true);
    setError("");
    try {
      if (mode === "secret") {
        const creds: OpsCredentials = { opsSecret: secret };
        await request("/ops/v1/merchants", creds);
        onLogin(creds);
      } else {
        const session = await request<{ token: string; email?: string }>(
          "/ops/v1/operators/sessions",
          undefined,
          { method: "POST", body: { email: email.trim(), password } },
        );
        onLogin({
          operatorToken: session.token,
          operatorEmail: session.email ?? email.trim(),
        });
      }
    } catch (err) {
      setError(err instanceof Error ? err.message : "Sign in failed");
    } finally {
      setBusy(false);
    }
  }

  return (
    <LoginLayout kind="Operations">
      <p className="muted">
        {mode === "secret"
          ? "Enter the operations secret to access the workspace."
          : "Sign in with an operator account email and password."}
      </p>
      <Form onSubmit={submit} submit="Sign in" busy={busy}>
        {mode === "secret" ? (
          <Field label="Operations secret">
            <input
              type="password"
              value={secret}
              onChange={(e) => setSecret(e.target.value)}
              required
              autoComplete="current-password"
            />
          </Field>
        ) : (
          <>
            <Field label="Operator email">
              <input
                type="email"
                value={email}
                onChange={(e) => setEmail(e.target.value)}
                required
                autoComplete="email"
                placeholder="ops@meridian.local"
              />
            </Field>
            <Field label="Password">
              <input
                type="password"
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                required
                autoComplete="current-password"
              />
            </Field>
          </>
        )}
        <Feedback error={error} />
      </Form>
      <button
        type="button"
        className="secondary"
        onClick={() => {
          setMode(mode === "secret" ? "operator" : "secret");
          setError("");
        }}
      >
        {mode === "secret"
          ? "Sign in as operator account"
          : "Use operations secret"}
      </button>
    </LoginLayout>
  );
}
