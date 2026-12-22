import {
  useEffect,
  useId,
  useRef,
  useState,
  type FormEvent,
  type KeyboardEvent,
  type ReactNode,
} from "react";
import { Link } from "./router";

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
  to?: string;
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
  sidebarFooter,
}: {
  kind: string;
  nav: NavItem[];
  active: string;
  onNavigate?: (id: string) => void;
  identity: string;
  onLogout: () => void;
  children: ReactNode;
  tools?: ReactNode;
  sidebarFooter?: ReactNode;
}) {
  const [expanded, setExpanded] = useState(false);
  return (
    <div className="shell">
      <a href="#main-content" className="skip-link visually-hidden">
        Skip to main content
      </a>
      <aside className={expanded ? "sidebar expanded" : "sidebar"}>
        <Brand />
        <div className="workspace-label">{kind} workspace</div>
        <nav aria-label="Primary">
          {nav.map((item) =>
            item.to ? (
              <Link
                key={item.id}
                to={item.to}
                active={active === item.id}
                className={active === item.id ? "nav-item active" : "nav-item"}
                onClick={() => setExpanded(false)}
              >
                <span className="nav-icon" aria-hidden="true">
                  {item.icon}
                </span>
                {item.label}
              </Link>
            ) : (
              <button
                type="button"
                className={active === item.id ? "nav-item active" : "nav-item"}
                aria-current={active === item.id ? "page" : undefined}
                key={item.id}
                onClick={() => {
                  onNavigate?.(item.id);
                  setExpanded(false);
                }}
              >
                <span className="nav-icon" aria-hidden="true">
                  {item.icon}
                </span>
                {item.label}
              </button>
            ),
          )}
        </nav>
        <div className="sidebar-bottom">
          {sidebarFooter}
          <a href={kind === "Merchant" ? "/operations/" : "/merchant/"}>
            {kind === "Merchant" ? "Operations portal" : "Merchant portal"}{" "}
            <span aria-hidden="true">↗</span>
          </a>
          <span>Local development</span>
        </div>
      </aside>
      <main id="main-content" className="workspace" tabIndex={-1}>
        <header className="topbar">
          <button
            type="button"
            className="mobile-menu"
            aria-label="Toggle navigation"
            aria-expanded={expanded}
            onClick={() => setExpanded(!expanded)}
          >
            ☰
          </button>
          <span className="top-label">
            {kind} / {nav.find((n) => n.id === active)?.label ?? active}
          </span>
          <div className="top-tools">
            {tools}
            <span className="identity" title={identity}>
              {identity}
            </span>
            <button
              type="button"
              className="secondary compact"
              onClick={onLogout}
            >
              Sign out
            </button>
          </div>
        </header>
        <div className="content">{children}</div>
      </main>
    </div>
  );
}

export interface BreadcrumbItem {
  label: string;
  to?: string;
}

export function PageHeading({
  title,
  description,
  action,
  breadcrumbs,
}: {
  title: string;
  description?: string;
  action?: ReactNode;
  breadcrumbs?: BreadcrumbItem[];
}) {
  return (
    <div className="page-heading">
      <div>
        {breadcrumbs && breadcrumbs.length > 0 && (
          <nav className="breadcrumbs" aria-label="Breadcrumb">
            <ol>
              {breadcrumbs.map((crumb, idx) => (
                <li key={crumb.label + idx}>
                  {crumb.to ? (
                    <Link to={crumb.to}>{crumb.label}</Link>
                  ) : (
                    <span aria-current="page">{crumb.label}</span>
                  )}
                </li>
              ))}
            </ol>
          </nav>
        )}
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
  const normalized = (value || "UNKNOWN").toUpperCase();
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
    "UP",
    "READY",
    "VERIFIED",
    "RELEASED",
    "PAID",
  ].includes(normalized)
    ? "good"
    : [
          "DECLINED",
          "BLOCK",
          "DEAD",
          "REJECTED",
          "LOST",
          "SUSPENDED",
          "EXCEPTIONS",
          "EXPIRED",
          "FAILED",
          "REVOKED",
          "DOWN",
        ].includes(normalized)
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
            "SCA_REQUIRED",
            "PARTIALLY_CAPTURED",
            "PROCESSING",
            "ESCALATED",
            "HELD",
            "QUEUED",
          ].includes(normalized)
        ? "warn"
        : "neutral";
  return (
    <span className={"status " + tone}>
      <span className="status-dot" aria-hidden="true" />
      {normalized.replaceAll("_", " ").toLowerCase()}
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
        <div className="feedback loading" aria-busy="true">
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
      {hint && <small>{hint}</small>}
      {children}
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
  caption,
}: {
  rows: T[];
  columns: Column<T>[];
  rowKey: (row: T) => string;
  onSelect?: (row: T) => void;
  empty?: string;
  caption?: string;
}) {
  if (!rows.length) return <div className="empty">{empty}</div>;
  return (
    <div
      className="table-wrap"
      role="region"
      tabIndex={0}
      aria-label={caption ?? "Data table"}
    >
      <table>
        {caption && <caption className="visually-hidden">{caption}</caption>}
        <thead>
          <tr>
            {columns.map((c) => (
              <th scope="col" key={c.label}>
                {c.label}
              </th>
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
                      if (e.key === "Enter" || e.key === " ") {
                        e.preventDefault();
                        onSelect(row);
                      }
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

export interface TabItem {
  id: string;
  label: string;
}

export function Tabs({
  label,
  tabs,
  active,
  onChange,
}: {
  label: string;
  tabs: TabItem[];
  active: string;
  onChange: (id: string) => void;
}) {
  const baseId = useId();
  function onKeyDown(e: KeyboardEvent<HTMLDivElement>) {
    const idx = tabs.findIndex((t) => t.id === active);
    if (idx < 0) return;
    let next = idx;
    if (e.key === "ArrowRight") next = (idx + 1) % tabs.length;
    else if (e.key === "ArrowLeft")
      next = (idx - 1 + tabs.length) % tabs.length;
    else if (e.key === "Home") next = 0;
    else if (e.key === "End") next = tabs.length - 1;
    else return;
    e.preventDefault();
    onChange(tabs[next].id);
    const el = document.getElementById(`${baseId}-tab-${tabs[next].id}`);
    el?.focus();
  }
  return (
    <div
      className="tabs-bar"
      role="tablist"
      aria-label={label}
      onKeyDown={onKeyDown}
    >
      {tabs.map((tab) => {
        const selected = tab.id === active;
        return (
          <button
            key={tab.id}
            id={`${baseId}-tab-${tab.id}`}
            type="button"
            role="tab"
            aria-selected={selected}
            tabIndex={selected ? 0 : -1}
            className="tab-btn"
            onClick={() => onChange(tab.id)}
          >
            {tab.label}
          </button>
        );
      })}
    </div>
  );
}

export function ModalDialog({
  open,
  title,
  onClose,
  children,
}: {
  open: boolean;
  title: string;
  onClose: () => void;
  children: ReactNode;
}) {
  const dialogRef = useRef<HTMLDialogElement>(null);
  const titleId = useId();

  useEffect(() => {
    const el = dialogRef.current;
    if (!el) return;
    if (open && !el.open) {
      if (typeof el.showModal === "function") {
        el.showModal();
      } else {
        el.setAttribute("open", "");
      }
    } else if (!open && el.open) {
      el.close();
    }
  }, [open]);

  if (!open) return null;

  return (
    <dialog
      ref={dialogRef}
      className="modal-dialog"
      aria-labelledby={titleId}
      {...({ closedby: "any" } as Record<string, string>)}
      onClose={() => {
        if (dialogRef.current) dialogRef.current.returnValue = "";
        onClose();
      }}
    >
      <div className="modal-header">
        <h1 id={titleId}>{title}</h1>
        <button
          type="button"
          className="secondary compact"
          aria-label="Close dialog"
          onClick={onClose}
        >
          Close
        </button>
      </div>
      <div className="modal-body">{children}</div>
    </dialog>
  );
}

export function JsonBlock({ value }: { value: unknown }) {
  return (
    <pre className="json-block">
      <code>{JSON.stringify(value, null, 2)}</code>
    </pre>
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
            ?.writeText(value)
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
