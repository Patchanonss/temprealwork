import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useState,
  type AnchorHTMLAttributes,
  type MouseEvent,
  type ReactNode,
} from "react";

export interface RouterLocation {
  pathname: string;
  search: string;
  query: URLSearchParams;
}

interface RouterContextValue {
  base: string;
  location: RouterLocation;
  navigate: (to: string, options?: { replace?: boolean }) => void;
  href: (to: string) => string;
}

const RouterContext = createContext<RouterContextValue | null>(null);

function normalizeBase(base: string): string {
  const trimmed = base.replace(/\/+$/, "");
  return trimmed.startsWith("/") ? trimmed : "/" + trimmed;
}

export function normalizePath(path: string): string {
  if (!path || path === "/") return "/";
  const withLeading = path.startsWith("/") ? path : "/" + path;
  const cleaned = withLeading.replace(/\/+$/, "");
  return cleaned || "/";
}

function stripBase(fullPathname: string, base: string): string {
  if (fullPathname === base || fullPathname === base + "/") return "/";
  if (fullPathname.startsWith(base + "/")) {
    return normalizePath(fullPathname.slice(base.length));
  }
  return normalizePath(fullPathname);
}

function readLocation(base: string): RouterLocation {
  const pathname = stripBase(window.location.pathname, base);
  const search = window.location.search || "";
  return { pathname, search, query: new URLSearchParams(search) };
}

export function matchRoute(
  pattern: string,
  pathname: string,
): Record<string, string> | null {
  const pParts = normalizePath(pattern).split("/").filter(Boolean);
  const aParts = normalizePath(pathname).split("/").filter(Boolean);
  if (pParts.length !== aParts.length) return null;
  const params: Record<string, string> = {};
  for (let i = 0; i < pParts.length; i++) {
    const p = pParts[i];
    const a = aParts[i];
    if (p.startsWith(":")) {
      try {
        params[p.slice(1)] = decodeURIComponent(a);
      } catch {
        params[p.slice(1)] = a;
      }
    } else if (p !== a) {
      return null;
    }
  }
  return params;
}

export function RouterProvider({
  base,
  children,
}: {
  base: string;
  children: ReactNode;
}) {
  const normalizedBase = normalizeBase(base);
  const [location, setLocation] = useState<RouterLocation>(() =>
    readLocation(normalizedBase),
  );

  useEffect(() => {
    const onPopState = () => setLocation(readLocation(normalizedBase));
    window.addEventListener("popstate", onPopState);
    return () => window.removeEventListener("popstate", onPopState);
  }, [normalizedBase]);

  const href = useCallback(
    (to: string) => {
      const [rawPath, rawSearch] = to.split("?");
      const rel = normalizePath(rawPath);
      const fullPath =
        rel === "/" ? normalizedBase + "/" : normalizedBase + rel;
      return rawSearch ? `${fullPath}?${rawSearch}` : fullPath;
    },
    [normalizedBase],
  );

  const navigate = useCallback(
    (to: string, options?: { replace?: boolean }) => {
      const target = href(to);
      if (options?.replace) {
        window.history.replaceState(null, "", target);
      } else {
        window.history.pushState(null, "", target);
      }
      setLocation(readLocation(normalizedBase));
    },
    [href, normalizedBase],
  );

  const value = useMemo(
    () => ({ base: normalizedBase, location, navigate, href }),
    [normalizedBase, location, navigate, href],
  );

  return (
    <RouterContext.Provider value={value}>{children}</RouterContext.Provider>
  );
}

export function useRouter(): RouterContextValue {
  const ctx = useContext(RouterContext);
  if (!ctx) throw new Error("useRouter must be used inside RouterProvider");
  return ctx;
}

export function useLocation(): RouterLocation {
  return useRouter().location;
}

export function useNavigate() {
  return useRouter().navigate;
}

export function useDocumentTitle(title: string) {
  useEffect(() => {
    document.title = title;
  }, [title]);
}

export function Link({
  to,
  active,
  onClick,
  children,
  ...rest
}: Omit<AnchorHTMLAttributes<HTMLAnchorElement>, "href"> & {
  to: string;
  active?: boolean;
}) {
  const { href, navigate } = useRouter();
  const resolvedHref = href(to);
  function handleClick(e: MouseEvent<HTMLAnchorElement>) {
    onClick?.(e);
    if (
      e.defaultPrevented ||
      e.button !== 0 ||
      e.metaKey ||
      e.ctrlKey ||
      e.shiftKey ||
      e.altKey ||
      rest.target === "_blank"
    ) {
      return;
    }
    e.preventDefault();
    navigate(to);
  }
  return (
    <a
      href={resolvedHref}
      aria-current={active ? "page" : undefined}
      onClick={handleClick}
      {...rest}
    >
      {children}
    </a>
  );
}
