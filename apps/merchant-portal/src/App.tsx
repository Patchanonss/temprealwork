import { useState } from "react";
import { request } from "../../shared/api";
import {
  matchRoute,
  RouterProvider,
  useLocation,
  useNavigate,
} from "../../shared/router";
import { CurrencySelect, Shell, type NavItem } from "../../shared/ui";
import { LoginPage, type MerchantCredentials } from "./features/auth/LoginPage";
import { OverviewPage } from "./features/overview/OverviewPage";
import { PaymentsPage } from "./features/payments/PaymentsPage";
import { FundsPage } from "./features/funds/FundsPage";
import { DisputesPage } from "./features/disputes/DisputesPage";
import { StatementsPage } from "./features/statements/StatementsPage";
import { WebhooksPage } from "./features/webhooks/WebhooksPage";

const nav: NavItem[] = [
  { id: "overview", label: "Overview", icon: "◫", to: "/" },
  { id: "payments", label: "Payments", icon: "↗", to: "/payments" },
  { id: "funds", label: "Money movement", icon: "⇄", to: "/funds" },
  { id: "disputes", label: "Disputes", icon: "⚑", to: "/disputes" },
  { id: "statements", label: "Statements", icon: "▤", to: "/statements" },
  { id: "webhooks", label: "Webhooks", icon: "⌘", to: "/webhooks" },
];

function MerchantRoutes({
  credentials,
  currency,
  onCurrency,
  onLogout,
}: {
  credentials: MerchantCredentials;
  currency: string;
  onCurrency: (c: string) => void;
  onLogout: () => void;
}) {
  const { pathname } = useLocation();

  const paymentDetail = matchRoute("/payments/:paymentId", pathname);
  const disputeDetail = matchRoute("/disputes/:disputeId", pathname);

  let active = "overview";
  let content = <OverviewPage credentials={credentials} currency={currency} />;

  if (pathname === "/payments" || paymentDetail) {
    active = "payments";
    content = (
      <PaymentsPage
        credentials={credentials}
        currency={currency}
        paymentId={paymentDetail?.paymentId}
      />
    );
  } else if (pathname === "/funds") {
    active = "funds";
    content = <FundsPage credentials={credentials} currency={currency} />;
  } else if (pathname === "/disputes" || disputeDetail) {
    active = "disputes";
    content = (
      <DisputesPage
        credentials={credentials}
        disputeId={disputeDetail?.disputeId}
      />
    );
  } else if (pathname === "/statements") {
    active = "statements";
    content = <StatementsPage credentials={credentials} currency={currency} />;
  } else if (pathname === "/webhooks") {
    active = "webhooks";
    content = <WebhooksPage credentials={credentials} />;
  }

  return (
    <Shell
      kind="Merchant"
      nav={nav}
      active={active}
      identity={credentials.merchantId}
      onLogout={onLogout}
      tools={<CurrencySelect value={currency} onChange={onCurrency} />}
    >
      {content}
    </Shell>
  );
}

function MerchantAppInner({
  initialCredentials,
}: {
  initialCredentials?: MerchantCredentials;
}) {
  const [credentials, setCredentials] = useState<
    MerchantCredentials | undefined
  >(initialCredentials);
  const [currency, setCurrency] = useState("USD");
  const navigate = useNavigate();

  if (!credentials) {
    return (
      <LoginPage
        onLogin={(value) => {
          setCredentials(value);
        }}
      />
    );
  }

  async function logout() {
    const current = credentials;
    setCredentials(undefined);
    navigate("/", { replace: true });
    if (current?.token.startsWith("mds_")) {
      await request("/v1/auth/sessions/current", current, {
        method: "DELETE",
      }).catch(() => {});
    }
  }

  return (
    <MerchantRoutes
      credentials={credentials}
      currency={currency}
      onCurrency={setCurrency}
      onLogout={logout}
    />
  );
}

export default function App({
  initialCredentials,
}: {
  initialCredentials?: MerchantCredentials;
} = {}) {
  return (
    <RouterProvider base="/merchant">
      <MerchantAppInner initialCredentials={initialCredentials} />
    </RouterProvider>
  );
}
