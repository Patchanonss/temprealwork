package processor

import (
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"sync"
	"testing"
)

func TestTransferRefundRecoveryAndLimit(t *testing.T) {
	path := filepath.Join(t.TempDir(), "state.json")
	p, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	capture := request()
	if _, err = p.Execute(capture); err != nil {
		t.Fatal(err)
	}
	capture.CommandID = "33333333-3333-3333-3333-333333333333"
	capture.Operation = "CAPTURE"
	capture.AmountMinor = 600
	if _, err = p.Execute(capture); err != nil {
		t.Fatal(err)
	}
	refund := TransferRequest{MovementID: "44444444-4444-4444-4444-444444444444", PaymentID: &capture.PaymentID, Type: "REFUND", AmountMinor: 500, Currency: "USD", Scenario: "DECLINE"}
	result, err := p.Transfer(refund)
	if err != nil || result.Outcome != "DECLINED" {
		t.Fatalf("decline: %+v %v", result, err)
	}
	refund.MovementID = "55555555-5555-5555-5555-555555555555"
	refund.Scenario = "TIMEOUT_ONCE"
	if _, err = p.Transfer(refund); !errors.Is(err, ErrTimeout) {
		t.Fatalf("timeout: %v", err)
	}
	p, err = Open(path)
	if err != nil {
		t.Fatal(err)
	}
	result, err = p.Transfer(refund)
	if err != nil || result.Outcome != "APPROVED" {
		t.Fatalf("retry: %+v %v", result, err)
	}
	refund.MovementID = "66666666-6666-6666-6666-666666666666"
	refund.AmountMinor = 101
	refund.Scenario = "APPROVE"
	if _, err = p.Transfer(refund); !errors.Is(err, ErrConflict) {
		t.Fatalf("over-refund: %v", err)
	}
	refund.AmountMinor = 100
	if _, err = p.Transfer(refund); err != nil {
		t.Fatal(err)
	}
}

func TestConcurrentPayoutRetry(t *testing.T) {
	p, err := Open(filepath.Join(t.TempDir(), "state.json"))
	if err != nil {
		t.Fatal(err)
	}
	bank := "bank"
	req := TransferRequest{MovementID: "99999999-9999-9999-9999-999999999999", BeneficiaryReference: &bank, Type: "PAYOUT", AmountMinor: 250, Currency: "USD", Scenario: "APPROVE"}
	var wg sync.WaitGroup
	results := make(chan error, 10)
	for i := 0; i < 10; i++ {
		wg.Add(1)
		go func() { defer wg.Done(); _, err := p.Transfer(req); results <- err }()
	}
	wg.Wait()
	close(results)
	for err := range results {
		if err != nil {
			t.Fatal(err)
		}
	}
	req.AmountMinor++
	if _, err = p.Transfer(req); !errors.Is(err, ErrConflict) {
		t.Fatalf("changed request: %v", err)
	}
}

func TestLegacySnapshotRefundUsesCapturedAmount(t *testing.T) {
	path := filepath.Join(t.TempDir(), "legacy.json")
	p, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	authorize := request()
	if _, err = p.Execute(authorize); err != nil {
		t.Fatal(err)
	}
	capture := authorize
	capture.CommandID = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"
	capture.Operation = "CAPTURE"
	capture.AmountMinor = 600
	if _, err = p.Execute(capture); err != nil {
		t.Fatal(err)
	}
	// Simulate the exact Phase 1 persisted representation.
	old := p.state.Payments[capture.PaymentID]
	old.CapturedMinor = 0
	p.state.Payments[capture.PaymentID] = old
	p.state.Transfers = nil
	data, err := json.Marshal(p.state)
	if err != nil {
		t.Fatal(err)
	}
	if err = os.WriteFile(path, data, 0600); err != nil {
		t.Fatal(err)
	}
	p, err = Open(path)
	if err != nil {
		t.Fatal(err)
	}
	refund := TransferRequest{MovementID: "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb", PaymentID: &capture.PaymentID,
		Type: "REFUND", AmountMinor: 601, Currency: "USD", Scenario: "APPROVE"}
	if _, err = p.Transfer(refund); !errors.Is(err, ErrConflict) {
		t.Fatalf("over-refund = %v", err)
	}
	refund.AmountMinor = 600
	if _, err = p.Transfer(refund); err != nil {
		t.Fatal(err)
	}
}
