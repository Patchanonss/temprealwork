package processor

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"regexp"
	"sort"
	"time"
)

var merchantPattern = regexp.MustCompile("^[A-Za-z0-9_-]{1,100}$")

type StatementLine struct {
	LineID      string `json:"lineId"`
	Type        string `json:"type"`
	Reference   string `json:"reference"`
	AmountMinor int64  `json:"amountMinor"`
	FeeMinor    int64  `json:"feeMinor"`
}

type ProviderStatement struct {
	MerchantID        string          `json:"merchantId"`
	ProviderReference string          `json:"providerReference"`
	Currency          string          `json:"currency"`
	From              time.Time       `json:"from"`
	To                time.Time       `json:"to"`
	Types             []string        `json:"types"`
	Lines             []StatementLine `json:"lines"`
}

// Statement reads the processor's durable outcomes, independently of core accounting.
// Older snapshots without merchant attribution or timestamps cannot be exported.
func (p *Processor) Statement(merchant, currency string, from, to time.Time) (ProviderStatement, error) {
	if !merchantPattern.MatchString(merchant) || !currencyPattern.MatchString(currency) ||
		!to.After(from) || to.Sub(from) > 366*24*time.Hour {
		return ProviderStatement{}, ErrInvalid
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	lines := make([]StatementLine, 0)
	inPeriod := func(recorded time.Time) bool {
		return !recorded.IsZero() && !recorded.Before(from) && recorded.Before(to)
	}
	for _, entry := range p.state.Commands {
		r := entry.Request
		if r.MerchantID == merchant && r.Currency == currency && r.Operation == "CAPTURE" &&
			entry.Result.Outcome == "APPROVED" && inPeriod(entry.RecordedAt) {
			lines = append(lines, StatementLine{LineID: r.CommandID, Type: "CAPTURE", Reference: r.PaymentID, AmountMinor: r.AmountMinor})
		}
	}
	for _, entry := range p.state.Transfers {
		r := entry.Request
		if r.MerchantID == merchant && r.Currency == currency && entry.Result.Outcome == "APPROVED" && inPeriod(entry.RecordedAt) {
			lines = append(lines, StatementLine{LineID: r.MovementID, Type: r.Type, Reference: r.MovementID, AmountMinor: r.AmountMinor})
		}
	}
	sort.Slice(lines, func(i, j int) bool { return lines[i].LineID < lines[j].LineID })
	report := ProviderStatement{MerchantID: merchant, Currency: currency, From: from.UTC(), To: to.UTC(),
		Types: []string{"CAPTURE", "REFUND", "PAYOUT"}, Lines: lines}
	payload, err := json.Marshal(report)
	if err != nil {
		return ProviderStatement{}, err
	}
	fingerprint := sha256.Sum256(payload)
	report.ProviderReference = "sim-" + hex.EncodeToString(fingerprint[:])
	return report, nil
}
