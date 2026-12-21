package processor

import (
	"errors"
	"path/filepath"
	"testing"
)

func TestProviderRoutingAndLegacyReplay(t *testing.T) {
	p, err := Open(filepath.Join(t.TempDir(), "state.json"))
	if err != nil {
		t.Fatal(err)
	}
	first := request()
	first.Provider = BankSimulator
	if _, err = p.Execute(first); err != nil {
		t.Fatal(err)
	}
	capture := first
	capture.CommandID = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"
	capture.Operation = "CAPTURE"
	capture.Provider = CardSimulator
	if _, err = p.Execute(capture); !errors.Is(err, ErrConflict) {
		t.Fatalf("cross-provider: %v", err)
	}
	capture.Provider = BankSimulator
	if _, err = p.Execute(capture); err != nil {
		t.Fatal(err)
	}
	refund := TransferRequest{MovementID: "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb", PaymentID: &capture.PaymentID, Type: "REFUND", AmountMinor: 10, Currency: "USD", Scenario: "APPROVE", Provider: CardSimulator}
	if _, err = p.Transfer(refund); !errors.Is(err, ErrConflict) {
		t.Fatalf("cross-provider refund: %v", err)
	}
	refund.Provider = BankSimulator
	if _, err = p.Transfer(refund); err != nil {
		t.Fatal(err)
	}
	legacy := request()
	legacy.PaymentID = "cccccccc-cccc-cccc-cccc-cccccccccccc"
	legacy.CommandID = "dddddddd-dddd-dddd-dddd-dddddddddddd"
	if _, err = p.Execute(legacy); err != nil {
		t.Fatal(err)
	}
	legacy.Provider = CardSimulator
	if _, err = p.Execute(legacy); err != nil {
		t.Fatalf("legacy replay: %v", err)
	}
}
