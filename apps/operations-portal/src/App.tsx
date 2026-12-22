import { useState } from "react";
import { request } from "../../shared/api";
import {
  Link,
  matchRoute,
  RouterProvider,
  useLocation,
  useNavigate,
} from "../../shared/router";
import {
  CurrencySelect,
  PageHeading,
  Panel,
  Shell,
  type NavItem,
} from "../../shared/ui";
import {
  OpsLoginPage,
  type OpsCredentials,
} from "./features/auth/OpsLoginPage";
import { DirectoryPage } from "./features/directory/DirectoryPage";
import { OperationalHealthPage } from "./features/health/OperationalHealthPage";
import { OperatorsPage } from "./features/operators/OperatorsPage";
import { DisputeDeadlinesPage } from "./features/disputes/DisputeDeadlinesPage";
import { MerchantOverviewPage } from "./features/overview/MerchantOverviewPage";
import { PaymentInvestigationPage } from "./features/payments/PaymentInvestigationPage";
import { KycPage } from "./features/kyc/KycPage";
import { RiskPage } from "./features/risk/RiskPage";
import { OpsFundsPage } from "./features/funds/OpsFundsPage";
import { OpsDisputesPage } from "./features/disputes/OpsDisputesPage";
import { ReconciliationPage } from "./features/reconciliation/ReconciliationPage";
import { AccessPage } from "./features/access/AccessPage";

function buildNav(merchantId?: string): NavItem[] {
  const globalNav: NavItem[] = [
    { id: "directory", label: "Directory", icon: "◫", to: "/directory" },
    { id: "health", label: "Health", icon: "♥", to: "/health" },
    { id: "operators", label: "Governance", icon: "⛨", to: "/operators" },
    {
      id: "deadlines",
      label: "Dispute queue",
      icon: "⏱",
      to: "/disputes/deadlines",
    },
  ];
  if (!merchantId) return globalNav;
  const prefix = `/merchants/${encodeURIComponent(merchantId)}`;
  return [
    ...globalNav,
    { id: "overview", label: "Overview", icon: "◈", to: `${prefix}/overview` },
    { id: "payments", label: "Payments", icon: "↗", to: `${prefix}/payments` },
    { id: "kyc", label: "KYC", icon: "✓", to: `${prefix}/kyc` },
    { id: "risk", label: "Risk review", icon: "◇", to: `${prefix}/risk` },
    { id: "funds", label: "Funds", icon: "↔", to: `${prefix}/funds` },
    { id: "disputes", label: "Disputes", icon: "◎", to: `${prefix}/disputes` },
    {
      id: "reconciliation",
      label: "Reconciliation",
      icon: "≋",
      to: `${prefix}/reconciliation`,
    },
    { id: "access", label: "Access", icon: "♙", to: `${prefix}/access` },
  ];
}

function OpsRoutes({
  credentials,
  currency,
  onCurrency,
  onLogout,
}: {
  credentials: OpsCredentials;
  currency: string;
  onCurrency: (c: string) => void;
  onLogout: () => void;
}) {
  const { pathname } = useLocation();

  const paymentDetail = matchRoute(
    "/merchants/:merchantId/payments/:paymentId",
    pathname,
  );
  const merchantSection = matchRoute(
    "/merchants/:merchantId/:section",
    pathname,
  );
  const merchantId =
    paymentDetail?.merchantId ?? merchantSection?.merchantId ?? undefined;

  let active = "directory";
  let content = <DirectoryPage credentials={credentials} />;

  if (pathname === "/health") {
    active = "health";
    content = <OperationalHealthPage credentials={credentials} />;
  } else if (pathname === "/operators") {
    active = "operators";
    content = <OperatorsPage credentials={credentials} />;
  } else if (pathname === "/disputes/deadlines") {
    active = "deadlines";
    content = <DisputeDeadlinesPage credentials={credentials} />;
  } else if (paymentDetail) {
    active = "payments";
    content = (
      <PaymentInvestigationPage
        credentials={credentials}
        merchantId={paymentDetail.merchantId}
        paymentId={paymentDetail.paymentId}
      />
    );
  } else if (merchantSection) {
    const { merchantId: mid, section } = merchantSection;
    active = section;
    if (section === "overview") {
      content = (
        <MerchantOverviewPage
          credentials={credentials}
          merchantId={mid}
          currency={currency}
        />
      );
    } else if (section === "payments") {
      content = (
        <PaymentInvestigationPage credentials={credentials} merchantId={mid} />
      );
    } else if (section === "kyc") {
      content = <KycPage credentials={credentials} merchantId={mid} />;
    } else if (section === "risk") {
      content = (
        <RiskPage
          credentials={credentials}
          merchantId={mid}
          currency={currency}
        />
      );
    } else if (section === "funds") {
      content = (
        <OpsFundsPage
          credentials={credentials}
          merchantId={mid}
          currency={currency}
        />
      );
    } else if (section === "disputes") {
      content = <OpsDisputesPage credentials={credentials} merchantId={mid} />;
    } else if (section === "reconciliation") {
      content = (
        <ReconciliationPage
          credentials={credentials}
          merchantId={mid}
          currency={currency}
        />
      );
    } else if (section === "access") {
      content = <AccessPage credentials={credentials} merchantId={mid} />;
    } else {
      content = (
        <>
          <PageHeading title="Page not found" />
          <Panel>
            <p className="muted">Unknown operations section: {section}</p>
            <div className="button-row">
              <Link to="/directory" className="primary">
                Back to directory
              </Link>
            </div>
          </Panel>
        </>
      );
    }
  }

  const identity =
    merchantId ??
    ("operatorEmail" in credentials && credentials.operatorEmail
      ? credentials.operatorEmail
      : "Operations");

  return (
    <Shell
      kind="Operations"
      nav={buildNav(merchantId)}
      active={active}
      identity={identity}
      onLogout={onLogout}
      tools={<CurrencySelect value={currency} onChange={onCurrency} />}
    >
      {content}
    </Shell>
  );
}

function OpsAppInner({
  initialCredentials,
}: {
  initialCredentials?: OpsCredentials;
}) {
  const [credentials, setCredentials] = useState<OpsCredentials | undefined>(
    initialCredentials,
  );
  const [currency, setCurrency] = useState("USD");
  const navigate = useNavigate();

  if (!credentials) {
    return <OpsLoginPage onLogin={setCredentials} />;
  }

  async function logout() {
    const current = credentials;
    setCredentials(undefined);
    navigate("/directory", { replace: true });
    if (current && "operatorToken" in current) {
      await request("/ops/v1/operators/sessions/current", current, {
        method: "DELETE",
      }).catch(() => {});
    }
  }

  return (
    <OpsRoutes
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
  initialCredentials?: OpsCredentials;
} = {}) {
  return (
    <RouterProvider base="/operations">
      <OpsAppInner initialCredentials={initialCredentials} />
    </RouterProvider>
  );
}
