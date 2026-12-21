package processor

import (
	"path/filepath"
	"testing"
	"time"
)

func TestStatementFiltersAndUsesStableContentReference(t *testing.T) {
	p, err := Open(filepath.Join(t.TempDir(), "state.json"))
	if err != nil {
		t.Fatal(err)
	}
	from := time.Now().UTC().Add(-time.Hour)
	to := from.Add(2 * time.Hour)
	authorization := request()
	authorization.MerchantID = "acme"
	if _, err = p.Execute(authorization); err != nil {
		t.Fatal(err)
	}
	capture := authorization
	capture.CommandID = "33333333-3333-3333-3333-333333333333"
	capture.Operation = "CAPTURE"
	capture.AmountMinor = 600
	if _, err = p.Execute(capture); err != nil {
		t.Fatal(err)
	}
	refund := TransferRequest{MerchantID: "acme", MovementID: "44444444-4444-4444-4444-444444444444", PaymentID: &capture.PaymentID, Type: "REFUND", AmountMinor: 100, Currency: "USD", Scenario: "APPROVE"}
	if _, err = p.Transfer(refund); err != nil {
		t.Fatal(err)
	}
	bank := "bank"
	payout := TransferRequest{MerchantID: "acme", MovementID: "55555555-5555-5555-5555-555555555555", BeneficiaryReference: &bank, Type: "PAYOUT", AmountMinor: 150, Currency: "USD", Scenario: "APPROVE"}
	if _, err = p.Transfer(payout); err != nil {
		t.Fatal(err)
	}
	declined := payout
	declined.MovementID = "66666666-6666-6666-6666-666666666666"
	declined.Scenario = "DECLINE"
	if _, err = p.Transfer(declined); err != nil {
		t.Fatal(err)
	}
	other := payout
	other.MovementID = "77777777-7777-7777-7777-777777777777"
	other.MerchantID = "other"
	if _, err = p.Transfer(other); err != nil {
		t.Fatal(err)
	}
	first, err := p.Statement("acme", "USD", from, to)
	if err != nil {
		t.Fatal(err)
	}
	if len(first.Lines) != 3 || first.Lines[0].Type != "CAPTURE" || first.Lines[0].Reference != capture.PaymentID || first.Lines[1].Type != "REFUND" || first.Lines[2].Type != "PAYOUT" {
		t.Fatalf("lines: %+v", first.Lines)
	}
	again, err := p.Statement("acme", "USD", from, to)
	if err != nil || first.ProviderReference != again.ProviderReference {
		t.Fatalf("unstable reference: %+v %v", again, err)
	}
	empty, err := p.Statement("acme", "USD", from.Add(-3*time.Hour), from.Add(-time.Hour))
	if err != nil || len(empty.Lines) != 0 {
		t.Fatalf("period: %+v %v", empty, err)
	}
	extra := payout
	extra.MovementID = "88888888-8888-8888-8888-888888888888"
	if _, err = p.Transfer(extra); err != nil {
		t.Fatal(err)
	}
	changed, err := p.Statement("acme", "USD", from, to)
	if err != nil || changed.ProviderReference == first.ProviderReference {
		t.Fatalf("reference unchanged: %+v %v", changed, err)
	}
}
