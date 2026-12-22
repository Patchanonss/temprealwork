package projection

import (
	"testing"
	"time"
)

func TestProjectionIdempotentAggregation(t *testing.T) {
	store := NewStore()
	now := time.Now().UTC()
	raw := []byte(`{"eventId":"evt-1","eventType":"payment.captured","merchantId":"m1","occurredAt":"` + now.Format(time.RFC3339Nano) + `","payload":{"currency":"USD","capturedMinor":750}}`)
	if !store.ApplyEnvelope(raw) {
		t.Fatal("expected first event to apply")
	}
	if store.ApplyEnvelope(raw) {
		t.Fatal("expected duplicate eventId to be ignored")
	}
	summary := store.Summary("m1")
	if summary.TotalEvents != 1 || summary.CapturedMinorByCurrency["USD"] != 750 {
		t.Fatalf("unexpected summary: %+v", summary)
	}
	empty := store.Summary("unknown")
	if empty.TotalEvents != 0 {
		t.Fatalf("expected 0 events for unknown merchant, got %+v", empty)
	}
}
