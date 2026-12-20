package processor

import (
	"errors"
	"path/filepath"
	"sync"
	"testing"
)

func request() Request {
	return Request{CommandID: "11111111-1111-1111-1111-111111111111", PaymentID: "22222222-2222-2222-2222-222222222222", Operation: "AUTHORIZE", AmountMinor: 1000, Currency: "USD", Scenario: "APPROVE"}
}

func TestRetryPersistsAndRejectsChangedRequest(t *testing.T) {
	path := filepath.Join(t.TempDir(), "state.json")
	p, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	req := request()
	expected, err := p.Execute(req)
	if err != nil {
		t.Fatal(err)
	}
	p, err = Open(path)
	if err != nil {
		t.Fatal(err)
	}
	actual, err := p.Execute(req)
	if err != nil || actual != expected {
		t.Fatalf("retry = %+v, %v", actual, err)
	}
	req.AmountMinor++
	if _, err = p.Execute(req); !errors.Is(err, ErrConflict) {
		t.Fatalf("changed command = %v", err)
	}
}

func TestTimeoutOncePersistsOutcome(t *testing.T) {
	path := filepath.Join(t.TempDir(), "state.json")
	p, _ := Open(path)
	req := request()
	req.Scenario = "TIMEOUT_ONCE"
	if _, err := p.Execute(req); !errors.Is(err, ErrTimeout) {
		t.Fatalf("first attempt = %v", err)
	}
	p, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	result, err := p.Execute(req)
	if err != nil || result.Outcome != "APPROVED" {
		t.Fatalf("retry = %+v, %v", result, err)
	}
}

func TestTransitions(t *testing.T) {
	p, _ := Open(filepath.Join(t.TempDir(), "state.json"))
	req := request()
	if _, err := p.Execute(req); err != nil {
		t.Fatal(err)
	}
	req.CommandID = "33333333-3333-3333-3333-333333333333"
	req.Operation = "CAPTURE"
	req.AmountMinor = 1001
	if _, err := p.Execute(req); !errors.Is(err, ErrConflict) {
		t.Fatalf("overcapture = %v", err)
	}
	req.AmountMinor = 600
	if _, err := p.Execute(req); err != nil {
		t.Fatal(err)
	}
	req.CommandID = "44444444-4444-4444-4444-444444444444"
	req.Operation = "CANCEL"
	req.AmountMinor = 0
	if _, err := p.Execute(req); !errors.Is(err, ErrConflict) {
		t.Fatalf("cancel captured = %v", err)
	}
}

func TestConcurrentDuplicate(t *testing.T) {
	p, _ := Open(filepath.Join(t.TempDir(), "state.json"))
	var wg sync.WaitGroup
	results := make(chan error, 20)
	for i := 0; i < 20; i++ {
		wg.Add(1)
		go func() { defer wg.Done(); _, err := p.Execute(request()); results <- err }()
	}
	wg.Wait()
	close(results)
	for err := range results {
		if err != nil {
			t.Fatal(err)
		}
	}
}

func TestInvalidRequests(t *testing.T) {
	cases := []func(*Request){
		func(r *Request) { r.CommandID = "bad" },
		func(r *Request) { r.Currency = "usd" },
		func(r *Request) { r.AmountMinor = 0 },
		func(r *Request) { r.Operation = "REFUND" },
		func(r *Request) { r.Scenario = "OTHER" },
	}
	for _, change := range cases {
		p, _ := Open(filepath.Join(t.TempDir(), "state.json"))
		req := request()
		change(&req)
		if _, err := p.Execute(req); !errors.Is(err, ErrInvalid) {
			t.Fatalf("request %+v: %v", req, err)
		}
	}
}
