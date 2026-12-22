package exports

import (
	"bytes"
	"context"
	"crypto/rand"
	"encoding/hex"
	"errors"
	"sync"
	"time"

	"meridian.local/reporting-worker/internal/statement"
)

type Source interface {
	Fetch(context.Context, statement.Query, string) (statement.Statement, error)
}

type Status string

const (
	StatusPending   Status = "PENDING"
	StatusRunning   Status = "RUNNING"
	StatusCompleted Status = "COMPLETED"
	StatusFailed    Status = "FAILED"
)

type Job struct {
	ID          string     `json:"jobId"`
	MerchantID  string     `json:"merchantId"`
	Currency    string     `json:"currency"`
	From        time.Time  `json:"from"`
	To          time.Time  `json:"to"`
	Status      Status     `json:"status"`
	RowCount    int        `json:"rowCount"`
	ErrorCode   string     `json:"errorCode,omitempty"`
	CreatedAt   time.Time  `json:"createdAt"`
	CompletedAt *time.Time `json:"completedAt,omitempty"`
}

type storedJob struct {
	meta Job
	csv  []byte
}

type Manager struct {
	source Source
	mu     sync.RWMutex
	jobs   map[string]*storedJob
	sem    chan struct{}
}

func NewManager(source Source, maxConcurrent int) *Manager {
	if maxConcurrent <= 0 {
		maxConcurrent = 4
	}
	return &Manager{
		source: source,
		jobs:   make(map[string]*storedJob),
		sem:    make(chan struct{}, maxConcurrent),
	}
}

func (m *Manager) Submit(q statement.Query, bearer string) Job {
	var raw [16]byte
	_, _ = rand.Read(raw[:])
	id := hex.EncodeToString(raw[:])
	now := time.Now().UTC()
	job := Job{
		ID:         id,
		MerchantID: q.MerchantID,
		Currency:   q.Currency,
		From:       q.From,
		To:         q.To,
		Status:     StatusPending,
		CreatedAt:  now,
	}
	m.mu.Lock()
	m.jobs[id] = &storedJob{meta: job}
	m.mu.Unlock()

	go m.run(id, q, bearer)
	return job
}

func (m *Manager) run(id string, q statement.Query, bearer string) {
	m.sem <- struct{}{}
	defer func() { <-m.sem }()

	m.mu.Lock()
	if s, ok := m.jobs[id]; ok {
		s.meta.Status = StatusRunning
	}
	m.mu.Unlock()

	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()

	report, err := m.source.Fetch(ctx, q, bearer)
	done := time.Now().UTC()
	if err != nil {
		code := "report_source_unavailable"
		var upstream *statement.UpstreamError
		if errors.As(err, &upstream) {
			code = upstream.Code
		}
		m.mu.Lock()
		if s, ok := m.jobs[id]; ok {
			s.meta.Status = StatusFailed
			s.meta.ErrorCode = code
			s.meta.CompletedAt = &done
		}
		m.mu.Unlock()
		return
	}

	var buf bytes.Buffer
	if err := statement.WriteCSV(&buf, report); err != nil {
		m.mu.Lock()
		if s, ok := m.jobs[id]; ok {
			s.meta.Status = StatusFailed
			s.meta.ErrorCode = "report_encoding_failed"
			s.meta.CompletedAt = &done
		}
		m.mu.Unlock()
		return
	}

	m.mu.Lock()
	if s, ok := m.jobs[id]; ok {
		s.meta.Status = StatusCompleted
		s.meta.RowCount = len(report.Items)
		s.meta.CompletedAt = &done
		s.csv = buf.Bytes()
	}
	m.mu.Unlock()
}

func (m *Manager) Get(merchantID, jobID string) (Job, bool) {
	m.mu.RLock()
	defer m.mu.RUnlock()
	s, ok := m.jobs[jobID]
	if !ok || s.meta.MerchantID != merchantID {
		return Job{}, false
	}
	return s.meta, true
}

func (m *Manager) Download(merchantID, jobID string) (Job, []byte, bool) {
	m.mu.RLock()
	defer m.mu.RUnlock()
	s, ok := m.jobs[jobID]
	if !ok || s.meta.MerchantID != merchantID {
		return Job{}, nil, false
	}
	return s.meta, append([]byte(nil), s.csv...), true
}
