package httpapi

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"sync/atomic"
	"testing"

	"meridian.local/provider-gateway/internal/processor"
)

func TestHTTPAuthenticationValidationAndDuplicateCallbacks(t *testing.T) {
	var callbacks atomic.Int32
	callback := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("X-Provider-Secret") != "secret" {
			t.Error("callback secret missing")
		}
		var result processor.Result
		if err := json.NewDecoder(r.Body).Decode(&result); err != nil || result.Outcome != "APPROVED" {
			t.Errorf("callback result: %+v %v", result, err)
		}
		callbacks.Add(1)
		w.WriteHeader(http.StatusOK)
	}))
	defer callback.Close()

	p, err := processor.Open(filepath.Join(t.TempDir(), "state.json"))
	if err != nil {
		t.Fatal(err)
	}
	handler := New(p, "secret", callback.URL)
	call := func(body, secret string) *httptest.ResponseRecorder {
		req := httptest.NewRequest(http.MethodPost, "/internal/v1/operations", bytes.NewBufferString(body))
		req.Header.Set("X-Provider-Secret", secret)
		rec := httptest.NewRecorder()
		handler.ServeHTTP(rec, req)
		return rec
	}
	if got := call("{}", "wrong").Code; got != http.StatusUnauthorized {
		t.Fatalf("unauthorized = %d", got)
	}
	if got := call("{", "secret").Code; got != http.StatusBadRequest {
		t.Fatalf("malformed = %d", got)
	}
	if got := call(`{"unknown":true}`, "secret").Code; got != http.StatusBadRequest {
		t.Fatalf("unknown field = %d", got)
	}
	body := `{"commandId":"11111111-1111-1111-1111-111111111111","paymentId":"22222222-2222-2222-2222-222222222222","operation":"AUTHORIZE","amountMinor":1000,"currency":"USD","scenario":"DUPLICATE_CALLBACK"}`
	if got := call(body, "secret").Code; got != http.StatusOK {
		t.Fatalf("operation = %d", got)
	}
	if got := callbacks.Load(); got != 2 {
		t.Fatalf("callbacks = %d", got)
	}
}
