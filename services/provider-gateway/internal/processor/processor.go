package processor

import (
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"sync"
	"time"
)

type Request struct {
	Provider    string `json:"provider,omitempty"`
	MerchantID  string `json:"merchantId,omitempty"`
	CommandID   string `json:"commandId"`
	PaymentID   string `json:"paymentId"`
	Operation   string `json:"operation"`
	AmountMinor int64  `json:"amountMinor"`
	Currency    string `json:"currency"`
	Scenario    string `json:"scenario"`
}

type Result struct {
	CommandID   string `json:"commandId"`
	PaymentID   string `json:"paymentId"`
	Operation   string `json:"operation"`
	AmountMinor int64  `json:"amountMinor"`
	Currency    string `json:"currency"`
	Outcome     string `json:"outcome"`
}

type Record struct {
	RecordedAt time.Time `json:"recordedAt,omitempty"`
	Request    Request   `json:"request"`
	Result     Result    `json:"result"`
}

type Payment struct {
	Provider        string `json:"provider,omitempty"`
	MerchantID      string `json:"merchantId,omitempty"`
	Currency        string `json:"currency"`
	AuthorizedMinor int64  `json:"authorizedMinor"`
	CapturedMinor   int64  `json:"capturedMinor,omitempty"`
	RefundedMinor   int64  `json:"refundedMinor,omitempty"`
	Status          string `json:"status"`
}

type snapshot struct {
	Commands  map[string]Record         `json:"commands"`
	Payments  map[string]Payment        `json:"payments"`
	Transfers map[string]TransferRecord `json:"transfers,omitempty"`
}

type Processor struct {
	mu    sync.Mutex
	path  string
	state snapshot
}

var (
	ErrInvalid      = errors.New("invalid operation")
	ErrConflict     = errors.New("operation conflict")
	ErrTimeout      = errors.New("simulated lost response")
	uuidPattern     = regexp.MustCompile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
	currencyPattern = regexp.MustCompile("^[A-Z]{3}$")
)

func Open(path string) (*Processor, error) {
	p := &Processor{path: path, state: snapshot{Commands: make(map[string]Record), Payments: make(map[string]Payment), Transfers: make(map[string]TransferRecord)}}
	data, err := os.ReadFile(path)
	if errors.Is(err, os.ErrNotExist) {
		return p, nil
	}
	if err != nil {
		return nil, err
	}
	if err := json.Unmarshal(data, &p.state); err != nil {
		return nil, err
	}
	if p.state.Commands == nil || p.state.Payments == nil {
		return nil, errors.New("invalid processor state")
	}
	if p.state.Transfers == nil {
		p.state.Transfers = make(map[string]TransferRecord)
	}
	// Phase 1 snapshots recorded captured amounts in completed command results.
	for _, command := range p.state.Commands {
		if command.Request.Operation == "CAPTURE" && command.Result.Outcome == "APPROVED" {
			payment := p.state.Payments[command.Request.PaymentID]
			if payment.CapturedMinor == 0 {
				payment.CapturedMinor = command.Request.AmountMinor
				p.state.Payments[command.Request.PaymentID] = payment
			}
		}
	}
	return p, nil
}

func validate(req Request) error {
	adapter, err := resolveAdapter(req.Provider)
	if err != nil || !adapter.Supports(req.Currency) {
		return ErrInvalid
	}
	if (req.MerchantID != "" && !merchantPattern.MatchString(req.MerchantID)) || !uuidPattern.MatchString(req.CommandID) || !uuidPattern.MatchString(req.PaymentID) || !currencyPattern.MatchString(req.Currency) {
		return ErrInvalid
	}
	switch req.Scenario {
	case "APPROVE", "DECLINE", "TIMEOUT_ONCE", "DUPLICATE_CALLBACK", "SCA_CHALLENGE":
	default:
		return ErrInvalid
	}
	switch req.Operation {
	case "AUTHORIZE", "CAPTURE":
		if req.AmountMinor <= 0 {
			return ErrInvalid
		}
	case "CANCEL", "EXPIRE":
		if req.AmountMinor != 0 {
			return ErrInvalid
		}
	case "REVERSE":
		if req.AmountMinor < 0 {
			return ErrInvalid
		}
	default:
		return ErrInvalid
	}
	return nil
}

// Execute persists the simulated processor outcome before exposing it to the caller.
// A repeat command receives the original result, including after a lost response.
func (p *Processor) Execute(req Request) (Result, error) {
	req.Provider = paymentProvider(req.Provider)
	if err := validate(req); err != nil {
		return Result{}, err
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	if existing, ok := p.state.Commands[req.CommandID]; ok {
		prior := existing.Request
		prior.Provider = paymentProvider(prior.Provider)
		// Legacy command snapshots did not carry merchant attribution.
		if prior.MerchantID == "" {
			prior.MerchantID = req.MerchantID
		}
		if prior != req {
			return Result{}, ErrConflict
		}
		return existing.Result, nil
	}

	current, exists := p.state.Payments[req.PaymentID]
	next := current
	if exists && paymentProvider(current.Provider) != req.Provider {
		return Result{}, ErrConflict
	}
	if exists && current.MerchantID != "" && current.MerchantID != req.MerchantID {
		return Result{}, ErrConflict
	}
	if exists && current.MerchantID == "" {
		next.MerchantID = req.MerchantID
	}
	outcome := "APPROVED"
	switch req.Operation {
	case "AUTHORIZE":
		if exists {
			return Result{}, ErrConflict
		}
		next = Payment{Provider: req.Provider, MerchantID: req.MerchantID, Currency: req.Currency, AuthorizedMinor: req.AmountMinor, Status: "AUTHORIZED"}
		if req.Scenario == "DECLINE" {
			outcome = "DECLINED"
			next.AuthorizedMinor = 0
			next.Status = "DECLINED"
		}
	case "CAPTURE":
		if !exists || (current.Status != "AUTHORIZED" && current.Status != "PARTIALLY_CAPTURED") || current.Currency != req.Currency || current.CapturedMinor+req.AmountMinor > current.AuthorizedMinor {
			return Result{}, ErrConflict
		}
		next.CapturedMinor = current.CapturedMinor + req.AmountMinor
		if next.CapturedMinor < current.AuthorizedMinor {
			next.Status = "PARTIALLY_CAPTURED"
		} else {
			next.Status = "CAPTURED"
		}
	case "CANCEL":
		if !exists || current.Status != "AUTHORIZED" || current.Currency != req.Currency {
			return Result{}, ErrConflict
		}
		next.Status = "CANCELED"
	case "EXPIRE":
		if !exists || current.Status != "AUTHORIZED" || current.Currency != req.Currency {
			return Result{}, ErrConflict
		}
		next.Status = "EXPIRED"
	case "REVERSE":
		if !exists || (current.Status != "AUTHORIZED" && current.Status != "PARTIALLY_CAPTURED" && current.Status != "CAPTURED") || current.Currency != req.Currency || req.AmountMinor > current.CapturedMinor {
			return Result{}, ErrConflict
		}
		next.Status = "REVERSED"
	}

	result := Result{CommandID: req.CommandID, PaymentID: req.PaymentID, Operation: req.Operation,
		AmountMinor: req.AmountMinor, Currency: req.Currency, Outcome: outcome}
	p.state.Commands[req.CommandID] = Record{Request: req, Result: result, RecordedAt: time.Now().UTC()}
	p.state.Payments[req.PaymentID] = next
	if err := p.save(); err != nil {
		delete(p.state.Commands, req.CommandID)
		if exists {
			p.state.Payments[req.PaymentID] = current
		} else {
			delete(p.state.Payments, req.PaymentID)
		}
		return Result{}, fmt.Errorf("persist processor outcome: %w", err)
	}
	if req.Scenario == "TIMEOUT_ONCE" && req.Operation == "AUTHORIZE" {
		return result, ErrTimeout
	}
	return result, nil
}

func (p *Processor) save() error {
	data, err := json.Marshal(p.state)
	if err != nil {
		return err
	}
	dir := filepath.Dir(p.path)
	if err := os.MkdirAll(dir, 0700); err != nil {
		return err
	}
	file, err := os.CreateTemp(dir, ".processor-*")
	if err != nil {
		return err
	}
	defer os.Remove(file.Name())
	if _, err := file.Write(data); err != nil {
		file.Close()
		return err
	}
	if err := file.Sync(); err != nil {
		file.Close()
		return err
	}
	if err := file.Close(); err != nil {
		return err
	}
	return os.Rename(file.Name(), p.path)
}

// Ready verifies that the processor state directory is accessible and writable.
func (p *Processor) Ready() error {
	p.mu.Lock()
	defer p.mu.Unlock()
	dir := filepath.Dir(p.path)
	if err := os.MkdirAll(dir, 0700); err != nil {
		return err
	}
	probe, err := os.CreateTemp(dir, ".ready-*")
	if err != nil {
		return err
	}
	name := probe.Name()
	_ = probe.Close()
	return os.Remove(name)
}
