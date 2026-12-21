package statement

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"
)

func TestParseQuery(t *testing.T) {
	for _, tc := range []struct {
		merchant, currency, from, to string
		valid                        bool
	}{
		{"acme", "USD", "2026-01-01T00:00:00Z", "2026-01-02T00:00:00Z", true},
		{"../acme", "USD", "2026-01-01T00:00:00Z", "2026-01-02T00:00:00Z", false},
		{"acme", "usd", "2026-01-01T00:00:00Z", "2026-01-02T00:00:00Z", false},
		{"acme", "USD", "bad", "2026-01-02T00:00:00Z", false},
		{"acme", "USD", "2026-01-02T00:00:00Z", "2026-01-01T00:00:00Z", false},
		{"acme", "USD", "2025-01-01T00:00:00Z", "2027-01-01T00:00:00Z", false},
	} {
		_, err := ParseQuery(tc.merchant, tc.currency, tc.from, tc.to)
		if (err == nil) != tc.valid {
			t.Errorf("ParseQuery(%+v): %v", tc, err)
		}
	}
}

func TestFetchRequestsAndHandlesUpstream(t *testing.T) {
	status := http.StatusOK
	body := `{"merchantId":"acme","currency":"USD","from":"2026-01-01T00:00:00Z","to":"2026-01-02T00:00:00Z","items":[]}`
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/v1/merchants/acme/reports/statement" || r.Header.Get("Authorization") != "Bearer token" ||
			r.URL.Query().Get("currency") != "USD" || r.URL.Query().Get("limit") != "10000" ||
			r.URL.Query().Get("from") != "2026-01-01T00:00:00Z" || r.URL.Query().Get("to") != "2026-01-02T00:00:00Z" {
			t.Errorf("unexpected request: %s %+v", r.URL, r.Header)
		}
		w.WriteHeader(status)
		fmt.Fprint(w, body)
	}))
	defer server.Close()
	client, err := NewClient(server.URL, time.Second)
	if err != nil {
		t.Fatal(err)
	}
	q, _ := ParseQuery("acme", "USD", "2026-01-01T00:00:00Z", "2026-01-02T00:00:00Z")
	if _, err = client.Fetch(context.Background(), q, "Bearer token"); err != nil {
		t.Fatal(err)
	}
	for _, tc := range []struct {
		status     int
		body       string
		wantStatus int
		code       string
	}{
		{403, `{"code":"forbidden"}`, 403, "forbidden"},
		{500, `{}`, 502, "report_source_unavailable"},
		{200, `{"merchantId":"acme","currency":"USD","from":"2026-01-01T00:00:00Z","to":"2026-01-02T00:00:00Z","items":[],"nextCursor":"more"}`, 422, "report_period_too_large"},
		{200, `{"merchantId":"other","currency":"USD","from":"2026-01-01T00:00:00Z","to":"2026-01-02T00:00:00Z","items":[]}`, 502, "invalid_report_source"},
	} {
		status, body = tc.status, tc.body
		_, err = client.Fetch(context.Background(), q, "Bearer token")
		var upstream *UpstreamError
		if !errors.As(err, &upstream) || upstream.Status != tc.wantStatus || upstream.Code != tc.code {
			t.Errorf("got %v, want %+v", err, tc)
		}
	}
}
