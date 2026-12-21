package httpapi

import (
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"testing"

	"meridian.local/provider-gateway/internal/processor"
)

func TestStatementHTTPAuthenticationAndPeriod(t *testing.T) {
	p, err := processor.Open(filepath.Join(t.TempDir(), "state.json"))
	if err != nil {
		t.Fatal(err)
	}
	handler := New(p, "secret", "")
	path := "/internal/v1/statements/acme?currency=USD&from=2026-01-01T00:00:00Z&to=2026-01-02T00:00:00Z"
	call := func(url, secret string) *httptest.ResponseRecorder {
		req := httptest.NewRequest(http.MethodGet, url, nil)
		req.Header.Set("X-Provider-Secret", secret)
		rec := httptest.NewRecorder()
		handler.ServeHTTP(rec, req)
		return rec
	}
	if rec := call(path, "wrong"); rec.Code != 401 {
		t.Fatalf("auth: %d %s", rec.Code, rec.Body.String())
	}
	if rec := call("/internal/v1/statements/acme?currency=USD&from=bad&to=bad", "secret"); rec.Code != 400 {
		t.Fatalf("date: %d %s", rec.Code, rec.Body.String())
	}
	if rec := call(path, "secret"); rec.Code != 200 {
		t.Fatalf("valid: %d %s", rec.Code, rec.Body.String())
	}
}
