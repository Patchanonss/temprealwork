package delivery

import (
	"context"
	"sync"
	"testing"
	"time"
)

func TestCircuitBreakerTransitions(t *testing.T) {
	now := time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)
	cb := NewCircuitBreaker(2, 10*time.Second)
	cb.now = func() time.Time { return now }

	origin := "http://merchant.local:8084"
	if !cb.Allow(origin) || cb.State(origin) != BreakerClosed {
		t.Fatal("expected initial CLOSED state")
	}
	cb.RecordFailure(origin)
	if cb.State(origin) != BreakerClosed {
		t.Fatal("expected CLOSED after 1 failure below threshold")
	}
	cb.RecordFailure(origin)
	if cb.State(origin) != BreakerOpen || cb.Allow(origin) {
		t.Fatal("expected OPEN after 2 failures")
	}
	now = now.Add(11 * time.Second)
	if cb.State(origin) != BreakerHalfOpen || !cb.Allow(origin) {
		t.Fatal("expected HALF_OPEN after cooldown")
	}
	cb.RecordSuccess(origin)
	if cb.State(origin) != BreakerClosed {
		t.Fatal("expected CLOSED after half-open success")
	}
}

type fakeQueue struct {
	mu        sync.Mutex
	leases    []Lease
	completed map[string]Outcome
}

func (q *fakeQueue) Claim(_ context.Context, _ int) ([]Lease, error) {
	q.mu.Lock()
	defer q.mu.Unlock()
	out := q.leases
	q.leases = nil
	return out, nil
}

func (q *fakeQueue) Complete(_ context.Context, deliveryID string, outcome Outcome) error {
	q.mu.Lock()
	defer q.mu.Unlock()
	q.completed[deliveryID] = outcome
	return nil
}

type fakeDeliverer struct{}

func (fakeDeliverer) Send(_ context.Context, lease Lease) Outcome {
	code := 200
	return Outcome{LeaseToken: lease.LeaseToken, StatusCode: &code}
}

func TestWorkerProcessesBatchConcurrently(t *testing.T) {
	q := &fakeQueue{
		leases: []Lease{
			{DeliveryID: "d1", LeaseToken: "t1"},
			{DeliveryID: "d2", LeaseToken: "t2"},
		},
		completed: make(map[string]Outcome),
	}
	w := Worker{Queue: q, Sender: fakeDeliverer{}, Batch: 10, Interval: time.Millisecond}
	w.runBatch(context.Background())
	if len(q.completed) != 2 {
		t.Fatalf("expected 2 completed deliveries, got %d", len(q.completed))
	}
}
