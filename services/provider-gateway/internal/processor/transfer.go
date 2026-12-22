package processor

import (
	"fmt"
	"time"
)

type TransferRequest struct {
	Provider             string  `json:"provider,omitempty"`
	MerchantID           string  `json:"merchantId,omitempty"`
	MovementID           string  `json:"movementId"`
	PaymentID            *string `json:"paymentId"`
	BeneficiaryReference *string `json:"beneficiaryReference"`
	Type                 string  `json:"type"`
	AmountMinor          int64   `json:"amountMinor"`
	Currency             string  `json:"currency"`
	Scenario             string  `json:"scenario"`
}

type TransferResult struct {
	MovementID  string  `json:"movementId"`
	PaymentID   *string `json:"paymentId"`
	Type        string  `json:"type"`
	AmountMinor int64   `json:"amountMinor"`
	Currency    string  `json:"currency"`
	Outcome     string  `json:"outcome"`
}

type TransferRecord struct {
	RecordedAt time.Time       `json:"recordedAt,omitempty"`
	Request    TransferRequest `json:"request"`
	Result     TransferResult  `json:"result"`
}

func copyString(value *string) *string {
	if value == nil {
		return nil
	}
	copy := *value
	return &copy
}

func copyResult(result TransferResult) TransferResult {
	result.PaymentID = copyString(result.PaymentID)
	return result
}

func samePointer(a, b *string) bool {
	if a == nil || b == nil {
		return a == b
	}
	return *a == *b
}

func sameTransfer(a, b TransferRequest) bool {
	return transferProvider(a.Provider, a.Type) == b.Provider && (a.MerchantID == "" || a.MerchantID == b.MerchantID) && a.MovementID == b.MovementID && samePointer(a.PaymentID, b.PaymentID) &&
		samePointer(a.BeneficiaryReference, b.BeneficiaryReference) && a.Type == b.Type &&
		a.AmountMinor == b.AmountMinor && a.Currency == b.Currency && a.Scenario == b.Scenario
}

func validateTransfer(req TransferRequest) error {
	adapter, err := resolveAdapter(req.Provider)
	if err != nil || (req.Type == "REFUND" && !adapter.Supports(req.Currency)) {
		return ErrInvalid
	}
	if (req.MerchantID != "" && !merchantPattern.MatchString(req.MerchantID)) || !uuidPattern.MatchString(req.MovementID) || !currencyPattern.MatchString(req.Currency) || req.AmountMinor <= 0 {
		return ErrInvalid
	}
	switch req.Scenario {
	case "APPROVE", "DECLINE", "TIMEOUT_ONCE":
	default:
		return ErrInvalid
	}
	switch req.Type {
	case "REFUND":
		if req.PaymentID == nil || !uuidPattern.MatchString(*req.PaymentID) || req.BeneficiaryReference != nil {
			return ErrInvalid
		}
	case "PAYOUT":
		if req.PaymentID != nil || req.BeneficiaryReference == nil || len(*req.BeneficiaryReference) == 0 || len(*req.BeneficiaryReference) > 100 {
			return ErrInvalid
		}
	default:
		return ErrInvalid
	}
	return nil
}

// Transfer simulates irreversible external movement and stores its outcome before replying.
// Retrying a movement identifier returns the same result after a lost response or restart.
func (p *Processor) Transfer(req TransferRequest) (TransferResult, error) {
	req.Provider = transferProvider(req.Provider, req.Type)
	if err := validateTransfer(req); err != nil {
		return TransferResult{}, err
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	if existing, ok := p.state.Transfers[req.MovementID]; ok {
		if !sameTransfer(existing.Request, req) {
			return TransferResult{}, ErrConflict
		}
		return copyResult(existing.Result), nil
	}

	var old Payment
	outcome := "APPROVED"
	if req.Scenario == "DECLINE" {
		outcome = "DECLINED"
	}
	if req.Type == "REFUND" {
		current, ok := p.state.Payments[*req.PaymentID]
		if !ok || (current.Status != "CAPTURED" && current.Status != "PARTIALLY_CAPTURED") || current.Currency != req.Currency || paymentProvider(current.Provider) != req.Provider ||
			(current.MerchantID != "" && current.MerchantID != req.MerchantID) ||
			req.AmountMinor > current.CapturedMinor-current.RefundedMinor {
			return TransferResult{}, ErrConflict
		}
		old = current
		if outcome == "APPROVED" {
			current.RefundedMinor += req.AmountMinor
			p.state.Payments[*req.PaymentID] = current
		}
	}
	result := TransferResult{MovementID: req.MovementID, PaymentID: req.PaymentID, Type: req.Type,
		AmountMinor: req.AmountMinor, Currency: req.Currency, Outcome: outcome}
	req.PaymentID = copyString(req.PaymentID)
	req.BeneficiaryReference = copyString(req.BeneficiaryReference)
	p.state.Transfers[req.MovementID] = TransferRecord{Request: req, Result: copyResult(result), RecordedAt: time.Now().UTC()}
	if err := p.save(); err != nil {
		delete(p.state.Transfers, req.MovementID)
		if req.Type == "REFUND" {
			p.state.Payments[*req.PaymentID] = old
		}
		return TransferResult{}, fmt.Errorf("persist transfer: %w", err)
	}
	if req.Scenario == "TIMEOUT_ONCE" {
		return result, ErrTimeout
	}
	return result, nil
}
