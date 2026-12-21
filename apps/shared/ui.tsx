import { useState, type ReactNode, type FormEvent } from "react";

export function Brand() {
  return (
    <div className="brand">
      <span className="brand-mark" aria-hidden="true">
        M
      </span>
      <span>
        meridian<span className="brand-pay">pay</span>
      </span>
    </div>
  );
}
export interface NavItem {
  id: string;
  label: string;
  icon: string;
}
export function Shell({
  kind,
  nav,
  active,
  onNavigate,
  identity,
  onLogout,
  children,
  tools,
}: {
  kind: string;
  nav: NavItem[];
  active: string;
  onNavigate: (id: string) => void;
  identity: string;
  onLogout: () => void;
  children: ReactNode;
  tools?: ReactNode;
}) {
  const [expanded, setExpanded] = useState(false);
  return (
    <div className="shell">
      <aside className={expanded ? "sidebar expanded" : "sidebar"}>
        <Brand />
        <div className="workspace-label">{kind} workspace</div>
        <nav aria-label="Main navigation">
          {nav.map((item) => (
            <button
              className={active === item.id ? "nav-item active" : "nav-item"}
              key={item.id}
              onClick={() => {
                onNavigate(item.id);
                setExpanded(false);
              }}
            >
              <span className="nav-icon" aria-hidden="true">
                {item.icon}
              </span>
              {item.label}
            </button>
          ))}
        </nav>
        <div className="sidebar-bottom">
          <a href={kind === "Merchant" ? "/operations/" : "/merchant/"}>
            {kind === "Merchant" ? "Operations portal" : "Merchant portal"}{" "}
            <span aria-hidden="true">↗</span>
          </a>
          <span>Local development</span>
        </div>
      </aside>
      <main className="workspace">
        <header className="topbar">
          <button
            className="mobile-menu"
            aria-label="Toggle navigation"
            onClick={() => setExpanded(!expanded)}
          >
            ☰
          </button>
          <span className="top-label">
            {kind} / {nav.find((n) => n.id === active)?.label}
          </span>
          <div className="top-tools">
            {tools}
            <span className="identity" title={identity}>
              {identity}
            </span>
            <button className="secondary compact" onClick={onLogout}>
              Sign out
            </button>
          </div>
        </header>
        <div className="content">{children}</div>
      </main>
    </div>
  );
}
export function PageHeading({
  title,
  description,
  action,
}: {
  title: string;
  description?: string;
  action?: ReactNode;
}) {
  return (
    <div className="page-heading">
      <div>
        <h1>{title}</h1>
        {description && <p>{description}</p>}
      </div>
      {action}
    </div>
  );
}
export function Panel({
  title,
  children,
  action,
  subtitle,
}: {
  title?: string;
  children: ReactNode;
  action?: ReactNode;
  subtitle?: string;
}) {
  return (
    <section className="panel">
      {title && (
        <div className="panel-heading">
          <div>
            <h2>{title}</h2>
            {subtitle && <p>{subtitle}</p>}
          </div>
          {action}
        </div>
      )}
      {children}
    </section>
  );
}
export function Metric({
  label,
  value,
  detail,
}: {
  label: string;
  value: ReactNode;
  detail?: string;
}) {
  return (
    <div className="metric">
      <div className="metric-label">{label}</div>
      <strong>{value}</strong>
      {detail && <span>{detail}</span>}
    </div>
  );
}
export function Status({ value }: { value: string }) {
  const tone = [
    "ACTIVE",
    "COMPLETED",
    "CAPTURED",
    "AUTHORIZED",
    "APPROVED",
    "DELIVERED",
    "MATCHED",
    "RESOLVED",
    "WON",
    "ALLOW",
  ].includes(value)
    ? "good"
    : [
          "DECLINED",
          "BLOCK",
          "DEAD",
          "REJECTED",
          "LOST",
          "SUSPENDED",
          "EXCEPTIONS",
        ].includes(value)
      ? "bad"
      : [
            "CREATED",
            "PENDING",
            "REQUESTED",
            "OPEN",
            "REVIEW",
            "RETRYING",
            "IN_FLIGHT",
            "SUBMITTED",
            "EVIDENCE_SUBMITTED",
            "INVESTIGATING",
          ].includes(value)
        ? "warn"
        : "neutral";
  return (
    <span className={"status " + tone}>
      <span className="status-dot" />
      {value.replaceAll("_", " ").toLowerCase()}
    </span>
  );
}
export function Feedback({
  error,
  message,
  loading,
}: {
  error?: string;
  message?: string;
  loading?: boolean;
}) {
  return (
    <>
      {error && (
        <div className="feedback error" role="alert">
          {error}
        </div>
      )}
      {message && (
        <div className="feedback success" role="status">
          {message}
        </div>
      )}
      {loading && (
        <div className="feedback loading" role="status">
          Loading…
        </div>
      )}
    </>
  );
}
export function Field({
  label,
  children,
  hint,
}: {
  label: string;
  children: ReactNode;
  hint?: string;
}) {
  return (
    <label className="field">
      <span>{label}</span>
      {children}
      {hint && <small>{hint}</small>}
    </label>
  );
}
export function Form({
  children,
  onSubmit,
  submit,
  busy,
}: {
  children: ReactNode;
  onSubmit: (event: FormEvent<HTMLFormElement>) => void;
  submit: string;
  busy?: boolean;
}) {
  return (
    <form className="action-form" onSubmit={onSubmit}>
      {children}
      <button className="primary" disabled={busy} type="submit">
        {busy ? "Working…" : submit}
      </button>
    </form>
  );
}
export interface Column<T> {
  label: string;
  render: (row: T) => ReactNode;
}
export function Table<T>({
  rows,
  columns,
  rowKey,
  onSelect,
  empty = "No records yet.",
}: {
  rows: T[];
  columns: Column<T>[];
  rowKey: (row: T) => string;
  onSelect?: (row: T) => void;
  empty?: string;
}) {
  if (!rows.length) return <div className="empty">{empty}</div>;
  return (
    <div className="table-wrap">
      <table>
        <thead>
          <tr>
            {columns.map((c) => (
              <th key={c.label}>{c.label}</th>
            ))}
          </tr>
        </thead>
        <tbody>
          {rows.map((row) => (
            <tr
              key={rowKey(row)}
              className={onSelect ? "selectable" : ""}
              onClick={onSelect ? () => onSelect(row) : undefined}
              onKeyDown={
                onSelect
                  ? (e) => {
                      if (e.key === "Enter") onSelect(row);
                    }
                  : undefined
              }
              tabIndex={onSelect ? 0 : undefined}
            >
              {columns.map((c) => (
                <td key={c.label}>{c.render(row)}</td>
              ))}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
export function LoginLayout({
  kind,
  children,
}: {
  kind: string;
  children: ReactNode;
}) {
  return (
    <div className="login-layout">
      <div className="login-hero">
        <Brand />
        <div className="hero-copy">
          <span className="hero-label">Meridian Pay</span>
          <h1>
            Financial operations,
            <br />
            in one place.
          </h1>
          <p>
            Manage money movement, settlements and payment operations in the
            local simulation workspace.
          </p>
          <div className="hero-line" />
        </div>
        <div className="hero-footer">
          Developer environment · Simulated funds
        </div>
      </div>
      <main className="login-main">
        <div className="login-card">
          <div className="login-mobile">
            <Brand />
          </div>
          <span className="login-kicker">{kind} workspace</span>
          <h2>Sign in</h2>
          {children}
          <a
            className="switch-link"
            href={kind === "Merchant" ? "/operations/" : "/merchant/"}
          >
            Open {kind === "Merchant" ? "operations" : "merchant"} workspace ↗
          </a>
        </div>
      </main>
    </div>
  );
}
export function Code({ value }: { value: string }) {
  const [copied, setCopied] = useState(false);
  return (
    <div className="code-box">
      <code>{value}</code>
      <button
        type="button"
        className="secondary compact"
        onClick={() =>
          navigator.clipboard
            .writeText(value)
            .then(() => setCopied(true))
            .catch(() => setCopied(false))
        }
      >
        {copied ? "Copied" : "Copy"}
      </button>
    </div>
  );
}
export function CurrencySelect({
  value,
  onChange,
}: {
  value: string;
  onChange: (value: string) => void;
}) {
  return (
    <select
      aria-label="Currency"
      value={value}
      onChange={(e) => onChange(e.target.value)}
    >
      {["USD", "EUR", "GBP", "THB", "JPY", "SGD"].map((c) => (
        <option key={c}>{c}</option>
      ))}
    </select>
  );
}
