package httpapi

import (
	"context"
	"errors"
	"meridian.local/reporting-worker/internal/statement"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

type fakeSource struct {
	report statement.Statement
	err    error
	calls  int
}

func (s *fakeSource) Fetch(_ context.Context, q statement.Query, token string) (statement.Statement, error) {
	s.calls++
	if q.MerchantID != "acme" || token != "Bearer token" {
		return statement.Statement{}, errors.New("incorrect request")
	}
	return s.report, s.err
}
func TestExportAuthenticationAndErrors(t *testing.T) {
	source := &fakeSource{report: statement.Statement{Currency: "USD"}}
	handler := New(source)
	path := "/v1/merchants/acme/reports/statement.csv?currency=USD&from=2026-01-01T00:00:00Z&to=2026-01-02T00:00:00Z"
	call := func(token string) *httptest.ResponseRecorder {
		req := httptest.NewRequest(http.MethodGet, path, nil)
		if token != "" {
			req.Header.Set("Authorization", token)
		}
		rec := httptest.NewRecorder()
		handler.ServeHTTP(rec, req)
		return rec
	}
	if rec := call(""); rec.Code != 401 || source.calls != 0 {
		t.Fatalf("unauthenticated: %d calls=%d", rec.Code, source.calls)
	}
	source.err = &statement.UpstreamError{Status: 403, Code: "forbidden"}
	if rec := call("Bearer token"); rec.Code != 403 || strings.Contains(rec.Body.String(), "journal_id") || !strings.Contains(rec.Body.String(), "forbidden") {
		t.Fatalf("cross-tenant: %d %s", rec.Code, rec.Body.String())
	}
	source.err = errors.New("unavailable")
	if rec := call("Bearer token"); rec.Code != 502 || strings.Contains(rec.Body.String(), "journal_id") {
		t.Fatalf("failure: %d %s", rec.Code, rec.Body.String())
	}
	source.err = nil
	if rec := call("Bearer token"); rec.Code != 200 || !strings.HasPrefix(rec.Header().Get("Content-Type"), "text/csv") || !strings.HasPrefix(rec.Body.String(), "journal_id,reference") {
		t.Fatalf("success: %d %s", rec.Code, rec.Body.String())
	}
}
