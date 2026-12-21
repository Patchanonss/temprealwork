import { useState, type FormEvent } from "react";
import { merchantPath, request, type Credentials } from "../../shared/api";
import {
  CurrencySelect,
  Feedback,
  Field,
  Form,
  LoginLayout,
  Shell,
  type NavItem,
} from "../../shared/ui";
import {
  Overview,
  Payments,
  MoneyMovement,
  Disputes,
  Statements,
  Webhooks,
} from "./Pages";

type MerchantCredentials = Extract<Credentials, { token: string }>;
const nav: NavItem[] = [
  { id: "overview", label: "Overview", icon: "◫" },
  { id: "payments", label: "Payments", icon: "↗" },
  { id: "funds", label: "Money movement", icon: "⇄" },
  { id: "disputes", label: "Disputes", icon: "⚑" },
  { id: "statements", label: "Statements", icon: "▤" },
  { id: "webhooks", label: "Webhooks", icon: "⌘" },
];

function Login({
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

export default function App() {
  const [credentials, setCredentials] = useState<MerchantCredentials>();
  const [active, setActive] = useState("overview");
  const [currency, setCurrency] = useState("USD");
  if (!credentials)
    return (
      <Login
        onLogin={(value) => {
          setCredentials(value);
          setActive("overview");
        }}
      />
    );
  async function logout() {
    const current = credentials;
    setCredentials(undefined);
    if (current?.token.startsWith("mds_"))
      await request("/v1/auth/sessions/current", current, {
        method: "DELETE",
      }).catch(() => {});
  }
  const props = { credentials, currency };
  return (
    <Shell
      kind="Merchant"
      nav={nav}
      active={active}
      onNavigate={setActive}
      identity={credentials.merchantId}
      onLogout={logout}
      tools={<CurrencySelect value={currency} onChange={setCurrency} />}
    >
      {active === "overview" && <Overview {...props} />}
      {active === "payments" && <Payments {...props} />}
      {active === "funds" && <MoneyMovement {...props} />}
      {active === "disputes" && <Disputes {...props} />}
      {active === "statements" && <Statements {...props} />}
      {active === "webhooks" && <Webhooks {...props} />}
    </Shell>
  );
}
