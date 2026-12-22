package statement

import (
	"bytes"
	"context"
	"encoding/json"
	"io"
	"net/http"
	"testing"
	"time"
)

type roundTripFunc func(*http.Request) (*http.Response, error)

func (f roundTripFunc) RoundTrip(r *http.Request) (*http.Response, error) { return f(r) }

func TestPaginatedFetchCombinesPagesAndEnforcesLimits(t *testing.T) {
	from := time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)
	to := from.Add(24 * time.Hour)
	c2 := "cursor-page-2"
	pages := map[string]Statement{
		"": {
			MerchantID: "m1", Currency: "USD", From: from, To: to,
			Items: []Item{{
				JournalID: "11111111-1111-1111-1111-111111111111",
				Reference: "22222222-2222-2222-2222-222222222221",
				Type: "CAPTURE", AmountMinor: 500, FeeMinor: 0, OccurredAt: from.Add(time.Minute),
			}},
			NextCursor: &c2,
		},
		"cursor-page-2": {
			MerchantID: "m1", Currency: "USD", From: from, To: to,
			Items: []Item{{
				JournalID: "11111111-1111-1111-1111-111111111112",
				Reference: "22222222-2222-2222-2222-222222222222",
				Type: "REFUND", AmountMinor: 200, FeeMinor: 0, OccurredAt: from.Add(2 * time.Minute),
			}},
			NextCursor: nil,
		},
	}

	client, err := NewClient("http://core.internal:8080", 5*time.Second)
	if err != nil {
		t.Fatalf("new client: %v", err)
	}
	client.PageSize = 1
	client.MaxPages = 5
	client.http.Transport = roundTripFunc(func(r *http.Request) (*http.Response, error) {
		cursor := r.URL.Query().Get("cursor")
		payload, _ := json.Marshal(pages[cursor])
		return &http.Response{
			StatusCode: http.StatusOK,
			Body:       io.NopCloser(bytes.NewReader(payload)),
			Header:     make(http.Header),
		}, nil
	})

	q := Query{MerchantID: "m1", Currency: "USD", From: from, To: to}
	res, err := client.Fetch(context.Background(), q, "Bearer tok")
	if err != nil {
		t.Fatalf("fetch failed: %v", err)
	}
	if len(res.Items) != 2 {
		t.Fatalf("expected 2 items across 2 pages, got %d", len(res.Items))
	}
	if res.Items[0].Type != "CAPTURE" || res.Items[1].Type != "REFUND" {
		t.Fatalf("unexpected item ordering: %+v", res.Items)
	}

	// Enforces MaxPages limit
	client.MaxPages = 1
	_, err = client.Fetch(context.Background(), q, "Bearer tok")
	if err == nil {
		t.Fatal("expected error when MaxPages exceeded")
	}
}
