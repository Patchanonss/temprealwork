import { useEffect, useState, useRef } from "react";

export class ApiError extends Error {
  constructor(
    public status: number,
    public code: string,
    message: string,
  ) {
    super(message);
  }
}

export type Credentials =
  | { token: string; merchantId: string }
  | { opsSecret: string }
  | { operatorToken: string; operatorEmail?: string };

export function authHeaders(credentials?: Credentials): Headers {
  const headers = new Headers({ Accept: "application/json" });
  if (credentials && "token" in credentials) {
    headers.set("Authorization", "Bearer " + credentials.token);
  } else if (credentials && "operatorToken" in credentials) {
    headers.set("Authorization", "Bearer " + credentials.operatorToken);
  } else if (credentials && "opsSecret" in credentials) {
    headers.set("X-Ops-Secret", credentials.opsSecret);
  }
  return headers;
}

export async function request<T>(
  path: string,
  credentials?: Credentials,
  options: {
    method?: string;
    body?: unknown;
    key?: string;
    signal?: AbortSignal;
  } = {},
): Promise<T> {
  const headers = authHeaders(credentials);
  if (options.key) headers.set("Idempotency-Key", options.key);
  if (options.body !== undefined) {
    headers.set("Content-Type", "application/json");
  }
  const response = await fetch(path, {
    method: options.method ?? "GET",
    headers,
    signal: options.signal,
    body: options.body === undefined ? undefined : JSON.stringify(options.body),
  });
  if (!response.ok) {
    const body = (await response.json().catch(() => ({}))) as {
      code?: string;
      message?: string;
      error?: string;
    };
    throw new ApiError(
      response.status,
      body.code ?? body.error ?? "request_failed",
      body.message ??
        body.code ??
        body.error ??
        `Request failed (${response.status})`,
    );
  }
  if (response.status === 204) return undefined as T;
  const text = await response.text();
  if (!text) return undefined as T;
  return JSON.parse(text) as T;
}

export function merchantPath(merchantId: string) {
  return `/v1/merchants/${encodeURIComponent(merchantId)}`;
}

export function merchantV2Path(merchantId: string) {
  return `/v2/merchants/${encodeURIComponent(merchantId)}`;
}

export function opsPath(merchantId: string) {
  return `/ops/v1/merchants/${encodeURIComponent(merchantId)}`;
}

function credentialKeyOf(credentials: Credentials): string {
  if ("token" in credentials) return credentials.token + credentials.merchantId;
  if ("operatorToken" in credentials) return credentials.operatorToken;
  return credentials.opsSecret;
}

export function useResource<T>(path: string | null, credentials: Credentials) {
  const [data, setData] = useState<T>();
  const [error, setError] = useState("");
  const [errorStatus, setErrorStatus] = useState<number | null>(null);
  const [loading, setLoading] = useState(false);
  const [revision, setRevision] = useState(0);
  const credentialKey = credentialKeyOf(credentials);
  useEffect(() => {
    if (!path) {
      setData(undefined);
      setError("");
      setErrorStatus(null);
      setLoading(false);
      return;
    }
    const controller = new AbortController();
    setLoading(true);
    setError("");
    setErrorStatus(null);
    setData(undefined);
    request<T>(path, credentials, { signal: controller.signal })
      .then(setData)
      .catch((e) => {
        if (!controller.signal.aborted) {
          setError(e instanceof Error ? e.message : "Unable to load data");
          setErrorStatus(e instanceof ApiError ? e.status : null);
        }
      })
      .finally(() => {
        if (!controller.signal.aborted) setLoading(false);
      });
    return () => controller.abort();
  }, [path, credentialKey, revision]);
  return {
    data,
    error,
    errorStatus,
    loading,
    reload: () => setRevision((v) => v + 1),
  };
}

// Preserve the same key after ambiguous failures or manual risk review. A successful
// request consumes the key, so a later intentional identical command is distinct.
export function useCommands(credentials: Credentials) {
  const keys = useRef(new Map<string, string>());
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState("");
  const [error, setError] = useState("");
  async function execute<T>(
    path: string,
    body?: unknown,
    method = "POST",
    idempotent = false,
  ): Promise<T | undefined> {
    const fingerprint = method + ":" + path + ":" + JSON.stringify(body);
    let key = keys.current.get(fingerprint);
    if (idempotent && !key) {
      key = crypto.randomUUID();
      keys.current.set(fingerprint, key);
    }
    setBusy(true);
    setError("");
    setMessage("");
    try {
      const result = await request<T>(path, credentials, {
        method,
        body,
        key: idempotent ? key : undefined,
      });
      keys.current.delete(fingerprint);
      setMessage("Operation completed.");
      return result;
    } catch (e) {
      setError(e instanceof Error ? e.message : "Operation failed");
      return undefined;
    } finally {
      setBusy(false);
    }
  }
  return { execute, busy, error, message, clearFeedback: () => { setError(""); setMessage(""); } };
}

export function minor(value: string): number {
  const n = Number(value);
  if (!Number.isSafeInteger(n) || n < 0 || value.trim() === "")
    throw new Error("Enter a nonnegative integer amount in minor units.");
  return n;
}

export function money(value: number | undefined | null, currency: string) {
  if (value === undefined || value === null) return "—";
  if (!Number.isSafeInteger(value)) return "Amount exceeds browser precision";
  try {
    const formatter = new Intl.NumberFormat("en-US", {
      style: "currency",
      currency,
    });
    const digits = formatter.resolvedOptions().maximumFractionDigits ?? 2;
    return formatter.format(value / 10 ** digits);
  } catch {
    return value.toLocaleString() + " " + currency;
  }
}

export function period(days = 30) {
  const now = new Date();
  return {
    from: new Date(now.getTime() - days * 86400000).toISOString(),
    to: now.toISOString(),
  };
}

export function query(values: Record<string, string>) {
  return new URLSearchParams(values).toString();
}

export function short(id: string | null | undefined) {
  return id ? id.slice(0, 8) + "…" : "—";
}

export function date(value: string | undefined | null) {
  return value
    ? new Date(value).toLocaleString("en-US", {
        dateStyle: "medium",
        timeStyle: "short",
      })
    : "—";
}

export function isUuid(value: string | null | undefined): boolean {
  if (!value) return false;
  return /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(
    value.trim(),
  );
}
