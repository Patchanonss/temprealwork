package httpapi

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"testing"

	"meridian.local/provider-gateway/internal/processor"
)

func TestReadyAndFaultInjection(t *testing.T) {
	p, err := processor.Open(filepath.Join(t.TempDir(), "state.json"))
	if err != nil {
		t.Fatalf("open: %v", err)
	}
	handler := New(p, "secret", "")

	// /ready returns 200
	rec := httptest.NewRecorder()
	handler.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/ready", nil))
	if rec.Code != http.StatusOK {
		t.Fatalf("expected 200 on /ready, got %d", rec.Code)
	}

	// Inject 1 fault on WALLET_SIMULATOR
	rule, _ := json.Marshal(FaultRule{Provider: processor.WalletSimulator, HTTPStatus: 503, Remaining: 1})
	req := httptest.NewRequest(http.MethodPost, "/internal/v1/faults", bytes.NewReader(rule))
	req.Header.Set("X-Provider-Secret", "secret")
	rec = httptest.NewRecorder()
	handler.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("set fault failed: %d", rec.Code)
	}

	opBody, _ := json.Marshal(processor.Request{
		Provider: processor.WalletSimulator, MerchantID: "m1",
		CommandID: "55555555-5555-5555-5555-555555555551",
		PaymentID: "55555555-5555-5555-5555-555555555552",
		Operation: "AUTHORIZE", AmountMinor: 300, Currency: "USD", Scenario: "APPROVE",
	})
	opReq := httptest.NewRequest(http.MethodPost, "/internal/v1/operations", bytes.NewReader(opBody))
	opReq.Header.Set("X-Provider-Secret", "secret")
	rec = httptest.NewRecorder()
	handler.ServeHTTP(rec, opReq)
	if rec.Code != http.StatusServiceUnavailable {
		t.Fatalf("expected 503 injected fault, got %d", rec.Code)
	}

	// Second call succeeds because Remaining was 1
	opReq2 := httptest.NewRequest(http.MethodPost, "/internal/v1/operations", bytes.NewReader(opBody))
	opReq2.Header.Set("X-Provider-Secret", "secret")
	rec = httptest.NewRecorder()
	handler.ServeHTTP(rec, opReq2)
	if rec.Code != http.StatusOK {
		t.Fatalf("expected 200 after fault exhausted, got %d", rec.Code)
	}
}
