import { useState, type FormEvent } from "react";
import { merchantPath, request, type Credentials } from "../../../../shared/api";
import { Feedback, Field, Form, LoginLayout } from "../../../../shared/ui";

export type MerchantCredentials = Extract<Credentials, { token: string }>;

export function LoginPage({
  onLogin,
}: {
  onLogin: (credentials: MerchantCredentials) => void;
}) {
  const [challenge, setChallenge] = useState(false);
  const [merchantId, setMerchantId] = useState("");
  const [token, setToken] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");

  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    setBusy(true);
    setError("");
    try {
      if (challenge) {
        const session = await request<{ token: string; merchantId: string }>(
          "/v1/auth/sessions",
          undefined,
          { method: "POST", body: { challengeToken: token.trim() } },
        );
        onLogin({ token: session.token, merchantId: session.merchantId });
      } else {
        const credentials = {
          merchantId: merchantId.trim(),
          token: token.trim(),
        };
        await request(
          merchantPath(credentials.merchantId) + "/balances/USD",
          credentials,
        );
        onLogin(credentials);
      }
    } catch (e) {
      setError(e instanceof Error ? e.message : "Sign in failed");
    } finally {
      setBusy(false);
    }
  }

  return (
    <LoginLayout kind="Merchant">
      <p className="muted">
        {challenge
          ? "Exchange a one-use invitation or login challenge."
          : "Use a merchant API key or an active member session."}
      </p>
      <Feedback error={error} />
      <Form submit="Continue" busy={busy} onSubmit={submit}>
        {!challenge && (
          <Field label="Merchant ID">
            <input
              required
              value={merchantId}
              onChange={(e) => setMerchantId(e.target.value)}
              placeholder="demo_merchant"
            />
          </Field>
        )}
        <Field label={challenge ? "Challenge token" : "Access token"}>
          <input
            required
            type="password"
            autoComplete="off"
            value={token}
            onChange={(e) => setToken(e.target.value)}
            placeholder={challenge ? "mdc_…" : "mdp_… or mds_…"}
          />
        </Field>
      </Form>
      <button
        className="secondary"
        type="button"
        onClick={() => {
          setChallenge(!challenge);
          setToken("");
          setError("");
        }}
      >
        {challenge ? "Use an API key or session" : "Use a login challenge"}
      </button>
    </LoginLayout>
  );
}
