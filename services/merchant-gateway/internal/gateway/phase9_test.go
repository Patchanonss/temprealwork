package gateway

import (
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestRateLimiterPerMerchantIsolationAndHeaders(t *testing.T) {
	limiter := NewMemoryRateLimiter(2, time.Minute)
	h, err := New(Config{
		CoreURL:             "http://127.0.0.1:19080",
		ReportingURL:        "http://127.0.0.1:19082",
		MerchantDirectory:   t.TempDir(),
		OperationsDirectory: t.TempDir(),
		RateLimiter:         limiter,
	})
	if err != nil {
		t.Fatalf("new gateway: %v", err)
	}

	// First 2 requests for m1 are allowed by limiter (will return 502 from closed upstream, not 429)
	for i := 0; i < 2; i++ {
		req := httptest.NewRequest(http.MethodGet, "/v2/merchants/m1/payments", nil)
		req.Header.Set("Authorization", "Bearer tok")
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		if rec.Code == http.StatusTooManyRequests {
			t.Fatalf("request %d unexpectedly rate-limited", i+1)
		}
		if rec.Header().Get("X-RateLimit-Limit") != "2" {
			t.Fatalf("missing X-RateLimit-Limit header")
		}
	}

	// 3rd request for m1 is rate-limited with 429 + Retry-After
	req := httptest.NewRequest(http.MethodGet, "/v2/merchants/m1/payments", nil)
	req.Header.Set("Authorization", "Bearer tok")
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusTooManyRequests {
		t.Fatalf("expected 429 on 3rd request, got %d", rec.Code)
	}
	if rec.Header().Get("Retry-After") == "" {
		t.Fatal("expected Retry-After header on 429")
	}

	// m2 still has its own independent quota
	req2 := httptest.NewRequest(http.MethodGet, "/v2/merchants/m2/payments", nil)
	req2.Header.Set("Authorization", "Bearer tok")
	rec2 := httptest.NewRecorder()
	h.ServeHTTP(rec2, req2)
	if rec2.Code == http.StatusTooManyRequests {
		t.Fatal("m2 should not be rate-limited by m1 quota")
	}
}

func TestSPAHistoryFallbackAndReportingRouteDetection(t *testing.T) {
	merchantDir := t.TempDir()
	opsDir := t.TempDir()
	if err := os.WriteFile(filepath.Join(merchantDir, "index.html"), []byte("<html>merchant-spa</html>"), 0644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(opsDir, "index.html"), []byte("<html>ops-spa</html>"), 0644); err != nil {
		t.Fatal(err)
	}
	h, err := New(Config{
		CoreURL:             "http://127.0.0.1:19080",
		ReportingURL:        "http://127.0.0.1:19082",
		MerchantDirectory:   merchantDir,
		OperationsDirectory: opsDir,
	})
	if err != nil {
		t.Fatalf("new gateway: %v", err)
	}

	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/merchant/payments/1234", nil))
	if rec.Code != http.StatusOK || !strings.Contains(rec.Body.String(), "merchant-spa") {
		t.Fatalf("expected merchant SPA index.html fallback, got %d %q", rec.Code, rec.Body.String())
	}

	rec2 := httptest.NewRecorder()
	h.ServeHTTP(rec2, httptest.NewRequest(http.MethodGet, "/operations/reconciliation/exceptions/99", nil))
	if rec2.Code != http.StatusOK || !strings.Contains(rec2.Body.String(), "ops-spa") {
		t.Fatalf("expected operations SPA index.html fallback, got %d %q", rec2.Code, rec2.Body.String())
	}

	if !isReportingRoute("/v1/merchants/m1/reports/exports") ||
		!isReportingRoute("/v1/merchants/m1/reports/exports/abc/download") ||
		!isReportingRoute("/v1/merchants/m1/reports/activity-summary") {
		t.Fatal("expected reporting routes to be recognized")
	}
}
