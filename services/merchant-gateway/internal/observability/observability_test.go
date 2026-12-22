package observability

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestParseOrCreateTraceparent(t *testing.T) {
	incoming := "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
	span := ParseOrCreate(incoming)
	if span.TraceID != "4bf92f3577b34da6a3ce929d0e0e4736" {
		t.Fatalf("expected trace id preserved, got %q", span.TraceID)
	}
	if span.SpanID == "00f067aa0ba902b7" || len(span.SpanID) != 16 {
		t.Fatalf("expected fresh 16-hex span id, got %q", span.SpanID)
	}
	if span.Flags != "01" {
		t.Fatalf("expected flags 01, got %q", span.Flags)
	}

	invalid := ParseOrCreate("00-00000000000000000000000000000000-00f067aa0ba902b7-01")
	if invalid.TraceID == "00000000000000000000000000000000" {
		t.Fatalf("expected all-zero trace id to be rejected")
	}
}

func TestNormalizeRoute(t *testing.T) {
	got := NormalizeRoute("/v2/merchants/acme_1/payments/550e8400-e29b-41d4-a716-446655440000/captures")
	want := "/v2/merchants/{id}/payments/{id}/captures"
	if got != want {
		t.Fatalf("got %q, want %q", got, want)
	}
}

func TestMetricsMiddlewareAndEndpoint(t *testing.T) {
	reg := NewRegistry("merchant-gateway")
	handler := reg.Wrap(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if tp := TraceparentFromContext(r.Context()); !strings.HasPrefix(tp, "00-4bf92f3577b34da6a3ce929d0e0e4736-") {
			t.Errorf("unexpected context traceparent: %q", tp)
		}
		w.WriteHeader(http.StatusOK)
	}))

	req := httptest.NewRequest(http.MethodGet, "/health", nil)
	req.Header.Set("traceparent", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01")
	rec := httptest.NewRecorder()
	handler.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("expected 200, got %d", rec.Code)
	}
	if !strings.HasPrefix(rec.Header().Get("traceparent"), "00-4bf92f3577b34da6a3ce929d0e0e4736-") {
		t.Fatalf("expected response traceparent, got %q", rec.Header().Get("traceparent"))
	}

	mReq := httptest.NewRequest(http.MethodGet, "/metrics", nil)
	mRec := httptest.NewRecorder()
	handler.ServeHTTP(mRec, mReq)
	if mRec.Code != http.StatusOK {
		t.Fatalf("expected 200 on /metrics, got %d", mRec.Code)
	}
	body := mRec.Body.String()
	for _, want := range []string{
		`meridian_service_info{service="merchant-gateway"} 1`,
		`meridian_http_requests_total{service="merchant-gateway",method="GET",route="/health",status="200"} 1`,
		`meridian_http_request_duration_seconds_count{service="merchant-gateway",method="GET",route="/health"} 1`,
		`go_goroutines{service="merchant-gateway"}`,
	} {
		if !strings.Contains(body, want) {
			t.Fatalf("metrics output missing %q:\n%s", want, body)
		}
	}
}
