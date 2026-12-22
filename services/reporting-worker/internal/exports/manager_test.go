package exports

import (
	"context"
	"strings"
	"testing"
	"time"

	"meridian.local/reporting-worker/internal/statement"
)

type fakeSource struct {
	stmt statement.Statement
	err  error
}

func (f fakeSource) Fetch(_ context.Context, _ statement.Query, _ string) (statement.Statement, error) {
	return f.stmt, f.err
}

func TestAsyncExportLifecycleAndMerchantIsolation(t *testing.T) {
	from := time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)
	to := from.Add(24 * time.Hour)
	src := fakeSource{stmt: statement.Statement{
		MerchantID: "m1", Currency: "USD", From: from, To: to,
		Items: []statement.Item{{
			JournalID: "11111111-1111-1111-1111-111111111111",
			Reference: "22222222-2222-2222-2222-222222222221",
			Type: "CAPTURE", AmountMinor: 1200, FeeMinor: 0, OccurredAt: from.Add(time.Minute),
		}},
	}}
	mgr := NewManager(src, 2)
	job := mgr.Submit(statement.Query{MerchantID: "m1", Currency: "USD", From: from, To: to}, "Bearer tok")

	deadline := time.Now().Add(2 * time.Second)
	for time.Now().Before(deadline) {
		got, ok := mgr.Get("m1", job.ID)
		if ok && got.Status == StatusCompleted {
			break
		}
		time.Sleep(10 * time.Millisecond)
	}

	got, csvBytes, ok := mgr.Download("m1", job.ID)
	if !ok || got.Status != StatusCompleted || got.RowCount != 1 {
		t.Fatalf("expected completed job with 1 row, got ok=%v %+v", ok, got)
	}
	if !strings.Contains(string(csvBytes), "CAPTURE") {
		t.Fatalf("unexpected CSV output: %s", string(csvBytes))
	}

	// Cross-merchant isolation
	if _, ok := mgr.Get("other-merchant", job.ID); ok {
		t.Fatal("expected other merchant to be denied access to export job")
	}
}
