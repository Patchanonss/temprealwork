package kafka

import (
	"testing"

	"meridian.local/notification-service/internal/email"
)

func TestHandleEventDispatchesEmailIdempotently(t *testing.T) {
	sim := email.NewSimulator("secret")
	raw := []byte(`{"eventId":"evt-99","eventType":"payment.captured","merchantId":"m1","payload":{"amountMinor":500}}`)
	if !HandleEvent(raw, sim) {
		t.Fatal("expected first event to dispatch email")
	}
	if HandleEvent(raw, sim) {
		t.Fatal("expected duplicate event to be ignored")
	}
	if len(sim.List("m1")) != 1 {
		t.Fatalf("expected 1 email, got %d", len(sim.List("m1")))
	}
}
