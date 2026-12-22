package gateway

import (
	"bytes"
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"log/slog"
	"net/http"
	"net/http/httputil"
	"net/url"
	"os"
	"path"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"time"

	"meridian.local/merchant-gateway/internal/observability"
)

const maxBody = 4 << 20

var requestIDPattern = regexp.MustCompile("^[A-Za-z0-9_-]{1,100}$")

type Config struct {
	CoreURL             string
	ReportingURL        string
	MerchantURL         string
	RiskURL             string
	SettlementURL       string
	MerchantDirectory   string
	OperationsDirectory string
	RateLimiter         RateLimiter
}

type Server struct {
	core        *httputil.ReverseProxy
	reporting   *httputil.ReverseProxy
	merchantMS  *httputil.ReverseProxy
	risk        *httputil.ReverseProxy
	settlement  *httputil.ReverseProxy
	merchant    http.Handler
	operations  http.Handler
	readiness   []string
	rateLimiter RateLimiter
	metrics     *observability.Registry
}

func New(config Config) (http.Handler, error) {
	core, err := proxy(config.CoreURL)
	if err != nil {
		return nil, err
	}
	reporting, err := proxy(config.ReportingURL)
	if err != nil {
		return nil, err
	}
	merchantURL := config.MerchantURL
	if merchantURL == "" {
		merchantURL = config.CoreURL
	}
	riskURL := config.RiskURL
	if riskURL == "" {
		riskURL = config.CoreURL
	}
	settlementURL := config.SettlementURL
	if settlementURL == "" {
		settlementURL = config.CoreURL
	}
	merchantMS, err := proxy(merchantURL)
	if err != nil {
		return nil, err
	}
	risk, err := proxy(riskURL)
	if err != nil {
		return nil, err
	}
	settlement, err := proxy(settlementURL)
	if err != nil {
		return nil, err
	}
	readiness := []string{
		strings.TrimRight(config.CoreURL, "/") + "/ready",
		strings.TrimRight(config.ReportingURL, "/") + "/health",
	}
	if config.MerchantURL != "" {
		readiness = append(readiness, strings.TrimRight(config.MerchantURL, "/")+"/ready")
	}
	if config.RiskURL != "" {
		readiness = append(readiness, strings.TrimRight(config.RiskURL, "/")+"/ready")
	}
	if config.SettlementURL != "" {
		readiness = append(readiness, strings.TrimRight(config.SettlementURL, "/")+"/ready")
	}
	return &Server{
		core:        core,
		reporting:   reporting,
		merchantMS:  merchantMS,
		risk:        risk,
		settlement:  settlement,
		readiness:   readiness,
		rateLimiter: config.RateLimiter,
		metrics:     observability.NewRegistry("merchant-gateway"),
		merchant:    spaFileServer("/merchant/", config.MerchantDirectory),
		operations:  spaFileServer("/operations/", config.OperationsDirectory),
	}, nil
}

func proxy(raw string) (*httputil.ReverseProxy, error) {
	target, err := url.Parse(raw)
	if err != nil || target.Host == "" || target.User != nil || target.RawQuery != "" || target.Fragment != "" ||
		(target.Scheme != "http" && target.Scheme != "https") {
		return nil, errors.New("invalid upstream URL")
	}
	transport := http.DefaultTransport.(*http.Transport).Clone()
	transport.ResponseHeaderTimeout = 15 * time.Second
	return &httputil.ReverseProxy{
		Transport: transport,
		Rewrite: func(request *httputil.ProxyRequest) {
			request.SetURL(target)
			request.SetXForwarded()
			request.Out.Header.Del("X-Provider-Secret")
			request.Out.Header.Del("X-Notification-Secret")
			request.Out.Header.Del("X-Internal-Secret")
			if !strings.HasPrefix(request.In.URL.Path, "/ops/") {
				request.Out.Header.Del("X-Ops-Secret")
			}
		},
		ModifyResponse: func(response *http.Response) error {
			response.Header.Set("Cache-Control", "no-store")
			response.Header.Del("X-Request-Id")
			response.Header.Del("traceparent")
			return nil
		},
		ErrorHandler: func(w http.ResponseWriter, _ *http.Request, _ error) { fail(w, 502, "upstream_unavailable") },
	}, nil
}

func (s *Server) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	requestID := r.Header.Get("X-Request-Id")
	if !requestIDPattern.MatchString(requestID) {
		var value [16]byte
		if _, err := rand.Read(value[:]); err != nil {
			fail(w, 500, "request_id_unavailable")
			return
		}
		requestID = hex.EncodeToString(value[:])
	}
	r.Header.Set("X-Request-Id", requestID)
	w.Header().Set("X-Request-Id", requestID)
	span := observability.ParseOrCreate(r.Header.Get("traceparent"))
	r.Header.Set("traceparent", span.Traceparent())
	w.Header().Set("traceparent", span.Traceparent())
	r = r.WithContext(observability.ContextWithSpan(r.Context(), span))
	w.Header().Set("X-Content-Type-Options", "nosniff")
	if r.URL.Path == "/metrics" {
		if r.Method != http.MethodGet {
			fail(w, 405, "method_not_allowed")
			return
		}
		s.metrics.ServeMetrics(w, r)
		return
	}
	s.metrics.IncInFlight()
	start := time.Now()
	tracked := &statusWriter{ResponseWriter: w, status: http.StatusOK}
	w = tracked
	defer func() {
		s.metrics.DecInFlight()
		elapsed := time.Since(start)
		route := observability.NormalizeRoute(r.URL.Path)
		s.metrics.RecordHTTP(r.Method, route, tracked.status, elapsed)
		slog.Info("http_request", "request_id", requestID, "trace_id", span.TraceID, "span_id", span.SpanID,
			"method", r.Method, "route", route, "status", tracked.status, "duration_ms", elapsed.Milliseconds())
	}()

	p := r.URL.Path
	raw := strings.ToLower(r.URL.EscapedPath())
	if strings.Contains(raw, "%2f") || strings.Contains(raw, "%5c") || strings.Contains(raw, "%2e") ||
		strings.Contains(raw, "%25") || strings.Contains(p, "\\") || (path.Clean(p) != p && path.Clean(p)+"/" != p) {
		fail(w, 400, "invalid_path")
		return
	}
	switch {
	case p == "/ready":
		if r.Method != http.MethodGet {
			fail(w, 405, "method_not_allowed")
			return
		}
		s.ready(w, r)
	case p == "/health":
		if r.Method != http.MethodGet {
			fail(w, 405, "method_not_allowed")
			return
		}
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(map[string]string{"status": "UP"})
	case p == "/" || p == "/merchant":
		http.Redirect(w, r, "/merchant/", http.StatusFound)
	case p == "/operations":
		http.Redirect(w, r, "/operations/", http.StatusFound)
	case strings.HasPrefix(p, "/merchant/"):
		servePortal(w, r, s.merchant)
	case strings.HasPrefix(p, "/operations/"):
		servePortal(w, r, s.operations)
	case strings.HasPrefix(p, "/v1/merchants/") || strings.HasPrefix(p, "/v2/merchants/"):
		if !strings.HasPrefix(r.Header.Get("Authorization"), "Bearer ") {
			fail(w, 401, "unauthorized")
			return
		}
		if !s.allowMerchantRequest(w, r, p) {
			return
		}
		if !readBody(w, r) {
			return
		}
		if isReportingRoute(p) {
			s.reporting.ServeHTTP(w, r)
		} else if isMerchantSettlementRoute(p) {
			s.settlement.ServeHTTP(w, r)
		} else {
			s.core.ServeHTTP(w, r)
		}
	case p == "/ops/v1/payments/expire-stale":
		if !hasOpsAuth(r) {
			fail(w, 401, "unauthorized")
			return
		}
		if !readBody(w, r) {
			return
		}
		s.core.ServeHTTP(w, r)
	case p == "/v1/auth/sessions" || p == "/v1/auth/sessions/current":
		if !readBody(w, r) {
			return
		}
		s.merchantMS.ServeHTTP(w, r)
	case p == "/ops/v1/operators/sessions" || p == "/ops/v1/operators/sessions/current":
		if !readBody(w, r) {
			return
		}
		s.merchantMS.ServeHTTP(w, r)
	case p == "/ops/v1/operational-health":
		if !hasOpsAuth(r) {
			fail(w, 401, "unauthorized")
			return
		}
		s.core.ServeHTTP(w, r)
	case p == "/ops/v1/operators" || strings.HasPrefix(p, "/ops/v1/operators/") ||
		p == "/ops/v1/approvals" || strings.HasPrefix(p, "/ops/v1/approvals/") ||
		p == "/ops/v1/kyc-rules" || strings.HasPrefix(p, "/ops/v1/kyc-rules/"):
		if !hasOpsAuth(r) {
			fail(w, 401, "unauthorized")
			return
		}
		if !readBody(w, r) {
			return
		}
		s.merchantMS.ServeHTTP(w, r)
	case p == "/ops/v1/disputes/deadline-queue":
		if !hasOpsAuth(r) {
			fail(w, 401, "unauthorized")
			return
		}
		s.settlement.ServeHTTP(w, r)
	case p == "/ops/v1/merchants" || strings.HasPrefix(p, "/ops/v1/merchants/"):
		if !hasOpsAuth(r) {
			fail(w, 401, "unauthorized")
			return
		}
		if !readBody(w, r) {
			return
		}
		if isRiskRoute(p) {
			s.risk.ServeHTTP(w, r)
		} else if isMerchantRoute(p) {
			s.merchantMS.ServeHTTP(w, r)
		} else if isOpsSettlementRoute(p) {
			s.settlement.ServeHTTP(w, r)
		} else {
			s.core.ServeHTTP(w, r)
		}
	default:
		fail(w, 404, "route_not_found")
	}
}

func hasOpsAuth(r *http.Request) bool {
	return r.Header.Get("X-Ops-Secret") != "" || strings.HasPrefix(r.Header.Get("Authorization"), "Bearer ")
}

func isRiskRoute(p string) bool {
	parts := strings.Split(strings.Trim(p, "/"), "/")
	// /ops/v1/merchants/{merchantId}/{segment}...
	if len(parts) < 5 {
		return false
	}
	switch parts[4] {
	case "risk-policies", "risk-assessments", "risk-rules", "risk-tier":
		return true
	default:
		return false
	}
}

func isMerchantRoute(p string) bool {
	parts := strings.Split(strings.Trim(p, "/"), "/")
	// /ops/v1/merchants
	if len(parts) <= 4 {
		return true
	}
	// /ops/v1/merchants/{merchantId}/{segment}...
	switch parts[4] {
	case "submit", "approve", "reject", "suspend", "resume", "reviews", "api-keys", "members", "kyc", "sessions":
		return true
	default:
		return false
	}
}

func isOpsSettlementRoute(p string) bool {
	parts := strings.Split(strings.Trim(p, "/"), "/")
	if len(parts) < 5 {
		return false
	}
	switch parts[4] {
	case "fee-schedule", "fees", "reserve-policy", "reserves", "holds",
		"settlement-schedule", "settlement-batches", "payout-policy",
		"payout-governance", "ledger", "adjustments", "reconciliation-exceptions",
		"dispute-cases":
		return true
	default:
		return false
	}
}

func isReportingRoute(p string) bool {
	if strings.HasSuffix(p, "/reports/statement.csv") || strings.HasSuffix(p, "/reports/activity-summary") {
		return true
	}
	parts := strings.Split(strings.Trim(p, "/"), "/")
	// /v1/merchants/{merchantId}/reports/exports...
	return len(parts) >= 5 && parts[3] == "reports" && parts[4] == "exports"
}

func (s *Server) allowMerchantRequest(w http.ResponseWriter, r *http.Request, p string) bool {
	if s.rateLimiter == nil {
		return true
	}
	parts := strings.Split(strings.Trim(p, "/"), "/")
	if len(parts) < 3 {
		return true
	}
	merchantID := parts[2]
	res := s.rateLimiter.Allow(r.Context(), merchantID)
	w.Header().Set("X-RateLimit-Limit", strconv.Itoa(res.Limit))
	w.Header().Set("X-RateLimit-Remaining", strconv.Itoa(res.Remaining))
	if !res.Allowed {
		w.Header().Set("Retry-After", strconv.Itoa(res.RetryAfterSec))
		fail(w, http.StatusTooManyRequests, "rate_limit_exceeded")
		return false
	}
	return true
}

func spaFileServer(prefix, dir string) http.Handler {
	fs := http.StripPrefix(prefix, http.FileServer(http.Dir(dir)))
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		rel := strings.TrimPrefix(r.URL.Path, prefix)
		if rel != "" && !strings.HasSuffix(rel, "/") && !strings.Contains(path.Base(rel), ".") {
			candidate := filepath.Join(dir, filepath.FromSlash(rel))
			if _, err := os.Stat(candidate); errors.Is(err, os.ErrNotExist) {
				index := filepath.Join(dir, "index.html")
				if _, ierr := os.Stat(index); ierr == nil {
					http.ServeFile(w, r, index)
					return
				}
			}
		}
		fs.ServeHTTP(w, r)
	})
}

func isMerchantSettlementRoute(p string) bool {
	parts := strings.Split(strings.Trim(p, "/"), "/")
	// /v1/merchants/{merchantId}/{segment}...
	if len(parts) < 4 {
		return false
	}
	switch parts[3] {
	case "reserves", "holds":
		return true
	case "balances":
		return len(parts) >= 6 && parts[5] == "extended"
	case "payments":
		return len(parts) >= 6 && parts[5] == "refund-allocation"
	default:
		return false
	}
}

func readBody(w http.ResponseWriter, r *http.Request) bool {
	if r.Body == nil || r.Body == http.NoBody {
		return true
	}
	if r.ContentLength > maxBody {
		fail(w, 413, "request_too_large")
		return false
	}
	payload, err := io.ReadAll(io.LimitReader(r.Body, maxBody+1))
	_ = r.Body.Close()
	if err != nil {
		fail(w, 400, "invalid_request")
		return false
	}
	if len(payload) > maxBody {
		fail(w, 413, "request_too_large")
		return false
	}
	r.Body = io.NopCloser(bytes.NewReader(payload))
	r.ContentLength = int64(len(payload))
	r.TransferEncoding = nil
	return true
}

func servePortal(w http.ResponseWriter, r *http.Request, handler http.Handler) {
	if r.Method != http.MethodGet && r.Method != http.MethodHead {
		fail(w, 405, "method_not_allowed")
		return
	}
	w.Header().Set("Content-Security-Policy", "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; connect-src 'self'; frame-ancestors 'none'")
	if strings.Contains(r.URL.Path, "/assets/") {
		w.Header().Set("Cache-Control", "public, max-age=31536000, immutable")
	} else {
		w.Header().Set("Cache-Control", "no-store")
	}
	handler.ServeHTTP(w, r)
}

func fail(w http.ResponseWriter, status int, code string) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(map[string]string{"code": code})
}

// statusWriter tracks the final status while preserving ResponseController access.
type statusWriter struct {
	http.ResponseWriter
	status  int
	written bool
}

func (w *statusWriter) Unwrap() http.ResponseWriter { return w.ResponseWriter }

func (w *statusWriter) WriteHeader(status int) {
	if !w.written && status >= 200 {
		w.status = status
		w.written = true
	}
	w.ResponseWriter.WriteHeader(status)
}

func (w *statusWriter) Write(body []byte) (int, error) {
	if !w.written {
		w.WriteHeader(http.StatusOK)
	}
	return w.ResponseWriter.Write(body)
}

func (s *Server) ready(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), 3*time.Second)
	defer cancel()
	client := &http.Client{CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	for _, endpoint := range s.readiness {
		request, err := http.NewRequestWithContext(ctx, http.MethodGet, endpoint, nil)
		if err != nil {
			fail(w, 503, "upstream_unavailable")
			return
		}
		response, err := client.Do(request)
		if err != nil {
			fail(w, 503, "upstream_unavailable")
			return
		}
		response.Body.Close()
		if response.StatusCode != http.StatusOK {
			fail(w, 503, "upstream_unavailable")
			return
		}
	}
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	_ = json.NewEncoder(w).Encode(map[string]string{"status": "UP"})
}
