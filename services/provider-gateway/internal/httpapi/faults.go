package httpapi

import (
	"sync"
	"time"
)

type FaultRule struct {
	Provider   string `json:"provider"`
	HTTPStatus int    `json:"httpStatus"`
	LatencyMs  int    `json:"latencyMs"`
	Remaining  int    `json:"remaining"` // <= 0 means persistent until cleared
}

type FaultInjector struct {
	mu    sync.Mutex
	rules map[string]*FaultRule
}

func NewFaultInjector() *FaultInjector {
	return &FaultInjector{rules: make(map[string]*FaultRule)}
}

func (f *FaultInjector) Set(rule FaultRule) {
	f.mu.Lock()
	defer f.mu.Unlock()
	if rule.HTTPStatus == 0 {
		rule.HTTPStatus = 503
	}
	cp := rule
	f.rules[rule.Provider] = &cp
}

func (f *FaultInjector) Clear(provider string) {
	f.mu.Lock()
	defer f.mu.Unlock()
	if provider == "" {
		f.rules = make(map[string]*FaultRule)
		return
	}
	delete(f.rules, provider)
}

func (f *FaultInjector) Apply(provider string) (statusCode int, delay time.Duration, injected bool) {
	f.mu.Lock()
	defer f.mu.Unlock()
	rule, ok := f.rules[provider]
	if !ok {
		return 0, 0, false
	}
	statusCode = rule.HTTPStatus
	delay = time.Duration(rule.LatencyMs) * time.Millisecond
	if rule.Remaining > 0 {
		rule.Remaining--
		if rule.Remaining == 0 {
			delete(f.rules, provider)
		}
	}
	return statusCode, delay, true
}
