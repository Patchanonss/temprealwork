package email

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"
)

func TestEmailSimulatorSendDedupeAndFilter(t *testing.T) {
	sim := NewSimulator("notif-secret")
	mux := http.NewServeMux()
	sim.Register(mux)

	body, _ := json.Marshal(Message{
		EventID:    "evt-1",
		MerchantID: "m1",
		Recipient:  "ops@m1.test",
		Subject:    "Captured",
		Body:       "ok",
	})
	req := httptest.NewRequest(http.MethodPost, "/internal/v1/email/send", bytes.NewReader(body))
	req.Header.Set("X-Notification-Secret", "notif-secret")
	rec := httptest.NewRecorder()
	mux.ServeHTTP(rec, req)
	if rec.Code != http.StatusCreated {
		t.Fatalf("expected 201, got %d", rec.Code)
	}

	// Duplicate eventId ignored
	req2 := httptest.NewRequest(http.MethodPost, "/internal/v1/email/send", bytes.NewReader(body))
	req2.Header.Set("X-Notification-Secret", "notif-secret")
	rec2 := httptest.NewRecorder()
	mux.ServeHTTP(rec2, req2)
	if rec2.Code != http.StatusOK {
		t.Fatalf("expected 200 for duplicate, got %d", rec2.Code)
	}
	if len(sim.List("m1")) != 1 {
		t.Fatalf("expected 1 email for m1, got %d", len(sim.List("m1")))
	}
	if len(sim.List("m2")) != 0 {
		t.Fatalf("expected 0 emails for m2")
	}
}
