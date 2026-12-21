package gateway

import (
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
)

func TestRoutingAndSecurity(t *testing.T) {
	core := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("X-Provider-Secret") != "" || r.Header.Get("X-Notification-Secret") != "" || r.Header.Get("X-Ops-Secret") != "" {
			t.Error("privileged header forwarded")
		}
		if r.Header.Get("Authorization") != "Bearer token" || r.Header.Get("X-Request-Id") != "trace-1" {
			t.Error("merchant headers missing")
		}
		w.WriteHeader(202)
	}))
	defer core.Close()
	reports := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { w.WriteHeader(203) }))
	defer reports.Close()
	dir := t.TempDir()
	if err := os.WriteFile(filepath.Join(dir, "index.html"), []byte("portal"), 0600); err != nil {
		t.Fatal(err)
	}
	handler, err := New(Config{CoreURL: core.URL, ReportingURL: reports.URL, MerchantDirectory: dir, OperationsDirectory: dir})
	if err != nil {
		t.Fatal(err)
	}
	tests := []struct {
		path string
		auth bool
		want int
	}{
		{"/internal/v1/notifications/claim", false, 404},
		{"/simulator/webhooks/a/received", false, 404},
		{"/v1/merchants/a/payments", false, 401},
		{"/v1/merchants/a/payments", true, 202},
		{"/v1/merchants/a/reports/statement.csv", true, 203},
		{"/merchant/", false, 200}, {"/operations/", false, 200},
	}
	for _, tt := range tests {
		r := httptest.NewRequest("GET", tt.path, nil)
		r.Header.Set("X-Request-Id", "trace-1")
		if tt.auth {
			r.Header.Set("Authorization", "Bearer token")
			r.Header.Set("X-Provider-Secret", "secret")
			r.Header.Set("X-Notification-Secret", "secret")
			r.Header.Set("X-Ops-Secret", "secret")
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

func TestReadinessRequiresBothUpstreams(t *testing.T) {
	core := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/ready" {
			t.Error("core readiness path was not used")
		}
		w.WriteHeader(http.StatusOK)
	}))
	defer core.Close()
	reports := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/health" {
			t.Error("reporting health path was not used")
		}
		w.WriteHeader(http.StatusOK)
	}))
	handler, err := New(Config{CoreURL: core.URL, ReportingURL: reports.URL})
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
	reports.Close()
	if got := request("/ready"); got != http.StatusServiceUnavailable {
		t.Fatalf("ready with stopped reporting worker returned %d", got)
	}
	if got := request("/health"); got != http.StatusOK {
		t.Fatalf("liveness with stopped reporting worker returned %d", got)
	}
}
