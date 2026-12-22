package gateway

import (
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestRoutingAndSecurity(t *testing.T) {
	core := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("X-Provider-Secret") != "" || r.Header.Get("X-Notification-Secret") != "" || r.Header.Get("X-Internal-Secret") != "" || (!strings.HasPrefix(r.URL.Path, "/ops/") && r.Header.Get("X-Ops-Secret") != "") {
			t.Errorf("privileged header forwarded to core on %s", r.URL.Path)
		}
		if r.Header.Get("Authorization") != "Bearer token" || r.Header.Get("X-Request-Id") != "trace-1" {
			t.Error("merchant headers missing")
		}
		w.WriteHeader(202)
	}))
	defer core.Close()
	reports := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { w.WriteHeader(203) }))
	defer reports.Close()
	merchantMS := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("X-Internal-Secret") != "" {
			t.Error("internal secret forwarded to merchant-management")
		}
		w.WriteHeader(204)
	}))
	defer merchantMS.Close()
	risk := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("X-Internal-Secret") != "" {
			t.Error("internal secret forwarded to risk-engine")
		}
		w.WriteHeader(205)
	}))
	defer risk.Close()
	settlement := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("X-Internal-Secret") != "" {
			t.Error("internal secret forwarded to settlement-operations")
		}
		w.WriteHeader(206)
	}))
	defer settlement.Close()

	dir := t.TempDir()
	if err := os.WriteFile(filepath.Join(dir, "index.html"), []byte("portal"), 0600); err != nil {
		t.Fatal(err)
	}
	handler, err := New(Config{
		CoreURL:             core.URL,
		ReportingURL:        reports.URL,
		MerchantURL:         merchantMS.URL,
		RiskURL:             risk.URL,
		SettlementURL:       settlement.URL,
		MerchantDirectory:   dir,
		OperationsDirectory: dir,
	})
	if err != nil {
		t.Fatal(err)
	}
	tests := []struct {
		path string
		auth bool
		ops  bool
		want int
	}{
		{"/internal/v1/notifications/claim", false, false, 404},
		{"/simulator/webhooks/a/received", false, false, 404},
		{"/v1/merchants/a/payments", false, false, 401},
		{"/v1/merchants/a/payments", true, false, 202},
		{"/v1/merchants/a/reports/statement.csv", true, false, 203},
		{"/v1/auth/sessions", false, false, 204},
		{"/ops/v1/operators/sessions", false, false, 204},
		{"/ops/v1/merchants", false, false, 401},
		{"/ops/v1/merchants", false, true, 204},
		{"/ops/v1/merchants/m1/kyc/documents", false, true, 204},
		{"/ops/v1/merchants/m1/sessions", false, true, 204},
		{"/ops/v1/merchants/m1/risk-policies/USD", false, true, 205},
		{"/ops/v1/merchants/m1/risk-rules", false, true, 205},
		{"/ops/v1/merchants/m1/risk-assessments", false, true, 205},
		{"/ops/v1/merchants/m1/disputes", true, false, 202},
		{"/ops/v1/disputes/deadline-queue", false, true, 206},
		{"/ops/v1/merchants/m1/fee-schedule", false, true, 206},
		{"/ops/v1/merchants/m1/settlement-batches/run", false, true, 206},
		{"/ops/v1/merchants/m1/payout-governance", false, true, 206},
		{"/ops/v1/merchants/m1/adjustments", false, true, 206},
		{"/v1/merchants/m1/balances/USD/extended", true, false, 206},
		{"/v1/merchants/m1/payments/p1/refund-allocation", true, false, 206},
		{"/v1/merchants/m1/reserves", true, false, 206},
		{"/ops/v1/approvals", false, true, 204},
		{"/ops/v1/kyc-rules/US", false, true, 204},
		{"/merchant/", false, false, 200},
		{"/operations/", false, false, 200},
	}
	for _, tt := range tests {
		r := httptest.NewRequest("GET", tt.path, nil)
		r.Header.Set("X-Request-Id", "trace-1")
		r.Header.Set("X-Internal-Secret", "internal")
		if tt.auth {
			r.Header.Set("Authorization", "Bearer token")
			r.Header.Set("X-Provider-Secret", "secret")
			r.Header.Set("X-Notification-Secret", "secret")
			r.Header.Set("X-Ops-Secret", "secret")
		}
		if tt.ops {
			r.Header.Set("X-Ops-Secret", "ops-secret")
		}
		w := httptest.NewRecorder()
		handler.ServeHTTP(w, r)
		if w.Code != tt.want {
			t.Errorf("%s got %d want %d", tt.path, w.Code, tt.want)
		}
		if w.Header().Get("X-Request-Id") != "trace-1" {
			t.Error("request ID lost")
		}
	}
}

func TestReadinessRequiresAllUpstreams(t *testing.T) {
	ok := func(want string) *httptest.Server {
		return httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if r.URL.Path != want {
				t.Errorf("got path %s want %s", r.URL.Path, want)
			}
			w.WriteHeader(http.StatusOK)
		}))
	}
	core := ok("/ready")
	defer core.Close()
	reports := ok("/health")
	defer reports.Close()
	merchantMS := ok("/ready")
	defer merchantMS.Close()
	risk := ok("/ready")
	handler, err := New(Config{
		CoreURL:      core.URL,
		ReportingURL: reports.URL,
		MerchantURL:  merchantMS.URL,
		RiskURL:      risk.URL,
	})
	if err != nil {
		t.Fatal(err)
	}
	request := func(path string) int {
		w := httptest.NewRecorder()
		handler.ServeHTTP(w, httptest.NewRequest(http.MethodGet, path, nil))
		return w.Code
	}
	if got := request("/ready"); got != http.StatusOK {
		t.Fatalf("ready returned %d", got)
	}
	risk.Close()
	if got := request("/ready"); got != http.StatusServiceUnavailable {
		t.Fatalf("ready with stopped risk-engine returned %d", got)
	}
	if got := request("/health"); got != http.StatusOK {
		t.Fatalf("liveness with stopped risk-engine returned %d", got)
	}
}
