package processor

import (
	"path/filepath"
	"testing"
)

func TestWalletAdapterMultiCaptureAndReversal(t *testing.T) {
	p, err := Open(filepath.Join(t.TempDir(), "state.json"))
	if err != nil {
		t.Fatalf("open: %v", err)
	}
	paymentID := "11111111-1111-1111-1111-111111111111"
	auth, err := p.Execute(Request{
		Provider: WalletSimulator, MerchantID: "m1",
		CommandID: "22222222-2222-2222-2222-222222222221", PaymentID: paymentID,
		Operation: "AUTHORIZE", AmountMinor: 1000, Currency: "AUD", Scenario: "APPROVE",
	})
	if err != nil || auth.Outcome != "APPROVED" {
		t.Fatalf("authorize failed: %v %+v", err, auth)
	}
	// First partial capture
	c1, err := p.Execute(Request{
		Provider: WalletSimulator, MerchantID: "m1",
		CommandID: "22222222-2222-2222-2222-222222222222", PaymentID: paymentID,
		Operation: "CAPTURE", AmountMinor: 400, Currency: "AUD", Scenario: "APPROVE",
	})
	if err != nil || c1.Outcome != "APPROVED" {
		t.Fatalf("capture 1 failed: %v", err)
	}
	// Over-capture fails
	if _, err := p.Execute(Request{
		Provider: WalletSimulator, MerchantID: "m1",
		CommandID: "22222222-2222-2222-2222-222222222223", PaymentID: paymentID,
		Operation: "CAPTURE", AmountMinor: 601, Currency: "AUD", Scenario: "APPROVE",
	}); err != ErrConflict {
		t.Fatalf("expected conflict on over-capture, got %v", err)
	}
	// Second partial capture
	if _, err := p.Execute(Request{
		Provider: WalletSimulator, MerchantID: "m1",
		CommandID: "22222222-2222-2222-2222-222222222224", PaymentID: paymentID,
		Operation: "CAPTURE", AmountMinor: 600, Currency: "AUD", Scenario: "APPROVE",
	}); err != nil {
		t.Fatalf("capture 2 failed: %v", err)
	}
	// Reversal succeeds
	rev, err := p.Execute(Request{
		Provider: WalletSimulator, MerchantID: "m1",
		CommandID: "22222222-2222-2222-2222-222222222225", PaymentID: paymentID,
		Operation: "REVERSE", AmountMinor: 1000, Currency: "AUD", Scenario: "APPROVE",
	})
	if err != nil || rev.Outcome != "APPROVED" {
		t.Fatalf("reverse failed: %v", err)
	}
}

func TestExpireOperationAndReady(t *testing.T) {
	p, err := Open(filepath.Join(t.TempDir(), "state.json"))
	if err != nil {
		t.Fatalf("open: %v", err)
	}
	if err := p.Ready(); err != nil {
		t.Fatalf("ready failed: %v", err)
	}
	paymentID := "33333333-3333-3333-3333-333333333333"
	if _, err := p.Execute(Request{
		Provider: CardSimulator, MerchantID: "m1",
		CommandID: "44444444-4444-4444-4444-444444444441", PaymentID: paymentID,
		Operation: "AUTHORIZE", AmountMinor: 500, Currency: "USD", Scenario: "APPROVE",
	}); err != nil {
		t.Fatalf("authorize: %v", err)
	}
	if _, err := p.Execute(Request{
		Provider: CardSimulator, MerchantID: "m1",
		CommandID: "44444444-4444-4444-4444-444444444442", PaymentID: paymentID,
		Operation: "EXPIRE", AmountMinor: 0, Currency: "USD", Scenario: "APPROVE",
	}); err != nil {
		t.Fatalf("expire: %v", err)
	}
	if _, err := p.Execute(Request{
		Provider: CardSimulator, MerchantID: "m1",
		CommandID: "44444444-4444-4444-4444-444444444443", PaymentID: paymentID,
		Operation: "CAPTURE", AmountMinor: 500, Currency: "USD", Scenario: "APPROVE",
	}); err != ErrConflict {
		t.Fatalf("expected conflict after expire, got %v", err)
	}
}
