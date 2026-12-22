package projection

import (
	"encoding/json"
	"sync"
	"time"
)

type Summary struct {
	MerchantID              string           `json:"merchantId"`
	TotalEvents             int64            `json:"totalEvents"`
	CountsByType            map[string]int64 `json:"countsByType"`
	CapturedMinorByCurrency map[string]int64 `json:"capturedMinorByCurrency"`
	SettledMinorByCurrency  map[string]int64 `json:"settledMinorByCurrency"`
	LastEventAt             *time.Time       `json:"lastEventAt,omitempty"`
}

type Envelope struct {
	EventID    string          `json:"eventId"`
	EventType  string          `json:"eventType"`
	MerchantID string          `json:"merchantId"`
	OccurredAt time.Time       `json:"occurredAt"`
	Payload    json.RawMessage `json:"payload"`
}

type Store struct {
	mu        sync.RWMutex
	seen      map[string]struct{}
	merchants map[string]*Summary
}

func NewStore() *Store {
	return &Store{
		seen:      make(map[string]struct{}),
		merchants: make(map[string]*Summary),
	}
}

func (s *Store) ApplyEnvelope(raw []byte) bool {
	var env Envelope
	if err := json.Unmarshal(raw, &env); err != nil || env.EventID == "" || env.MerchantID == "" {
		return false
	}
	var details struct {
		Currency      string `json:"currency"`
		AmountMinor   int64  `json:"amountMinor"`
		CapturedMinor int64  `json:"capturedMinor"`
		NetMinor      int64  `json:"netMinor"`
	}
	_ = json.Unmarshal(env.Payload, &details)
	amount := details.AmountMinor
	if env.EventType == "payment.captured" && details.CapturedMinor > 0 {
		amount = details.CapturedMinor
	}
	if env.EventType == "settlement.batch_completed" && details.NetMinor > 0 {
		amount = details.NetMinor
	}
	return s.Apply(env.EventID, env.MerchantID, env.EventType, details.Currency, amount, env.OccurredAt)
}

func (s *Store) Apply(eventID, merchantID, eventType, currency string, amountMinor int64, occurredAt time.Time) bool {
	if eventID == "" || merchantID == "" {
		return false
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if _, dup := s.seen[eventID]; dup {
		return false
	}
	s.seen[eventID] = struct{}{}
	sum, ok := s.merchants[merchantID]
	if !ok {
		sum = &Summary{
			MerchantID:              merchantID,
			CountsByType:            make(map[string]int64),
			CapturedMinorByCurrency: make(map[string]int64),
			SettledMinorByCurrency:  make(map[string]int64),
		}
		s.merchants[merchantID] = sum
	}
	sum.TotalEvents++
	sum.CountsByType[eventType]++
	if currency != "" && amountMinor > 0 {
		switch eventType {
		case "payment.captured":
			sum.CapturedMinorByCurrency[currency] += amountMinor
		case "settlement.batch_completed":
			sum.SettledMinorByCurrency[currency] += amountMinor
		}
	}
	ts := occurredAt
	if ts.IsZero() {
		ts = time.Now().UTC()
	}
	if sum.LastEventAt == nil || ts.After(*sum.LastEventAt) {
		sum.LastEventAt = &ts
	}
	return true
}

func (s *Store) Summary(merchantID string) Summary {
	s.mu.RLock()
	defer s.mu.RUnlock()
	sum, ok := s.merchants[merchantID]
	if !ok {
		return Summary{
			MerchantID:              merchantID,
			CountsByType:            map[string]int64{},
			CapturedMinorByCurrency: map[string]int64{},
			SettledMinorByCurrency:  map[string]int64{},
		}
	}
	out := Summary{
		MerchantID:              sum.MerchantID,
		TotalEvents:             sum.TotalEvents,
		CountsByType:            make(map[string]int64, len(sum.CountsByType)),
		CapturedMinorByCurrency: make(map[string]int64, len(sum.CapturedMinorByCurrency)),
		SettledMinorByCurrency:  make(map[string]int64, len(sum.SettledMinorByCurrency)),
	}
	for k, v := range sum.CountsByType {
		out.CountsByType[k] = v
	}
	for k, v := range sum.CapturedMinorByCurrency {
		out.CapturedMinorByCurrency[k] = v
	}
	for k, v := range sum.SettledMinorByCurrency {
		out.SettledMinorByCurrency[k] = v
	}
	if sum.LastEventAt != nil {
		cp := *sum.LastEventAt
		out.LastEventAt = &cp
	}
	return out
}
