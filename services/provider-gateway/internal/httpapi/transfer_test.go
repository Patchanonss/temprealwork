package httpapi

import (
	"bytes"
	"meridian.local/provider-gateway/internal/processor"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"testing"
)

func TestTransferHTTPAuthenticationAndValidation(t *testing.T) {
	p, err := processor.Open(filepath.Join(t.TempDir(), "state.json"))
	if err != nil {
		t.Fatal(err)
	}
	handler := New(p, "secret", "")
	call := func(body, secret string) int {
		req := httptest.NewRequest(http.MethodPost, "/internal/v1/transfers", bytes.NewBufferString(body))
		req.Header.Set("X-Provider-Secret", secret)
		rec := httptest.NewRecorder()
		handler.ServeHTTP(rec, req)
		return rec.Code
	}
	valid := `{"movementId":"99999999-9999-9999-9999-999999999999","beneficiaryReference":"bank","type":"PAYOUT","amountMinor":250,"currency":"USD","scenario":"APPROVE"}`
	for _, tc := range []struct {
		body, secret string
		want         int
	}{
		{valid, "bad", 401}, {"{", "secret", 400}, {`{"unknown":true}`, "secret", 400}, {valid + " {}", "secret", 400}, {valid, "secret", 200}, {valid, "secret", 200},
	} {
		if got := call(tc.body, tc.secret); got != tc.want {
			t.Errorf("got %d want %d", got, tc.want)
		}
	}
}
