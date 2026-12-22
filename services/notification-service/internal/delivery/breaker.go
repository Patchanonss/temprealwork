package delivery

import (
	"sync"
	"time"
)

type BreakerState string

const (
	BreakerClosed   BreakerState = "CLOSED"
	BreakerOpen     BreakerState = "OPEN"
	BreakerHalfOpen BreakerState = "HALF_OPEN"
)

type endpointState struct {
	failures int
	openedAt time.Time
	state    BreakerState
}

type CircuitBreaker struct {
	mu        sync.Mutex
	threshold int
	cooldown  time.Duration
	now       func() time.Time
	endpoints map[string]*endpointState
}

func NewCircuitBreaker(threshold int, cooldown time.Duration) *CircuitBreaker {
	if threshold <= 0 {
		threshold = 5
	}
	if cooldown <= 0 {
		cooldown = 15 * time.Second
	}
	return &CircuitBreaker{
		threshold: threshold,
		cooldown:  cooldown,
		now:       time.Now,
		endpoints: make(map[string]*endpointState),
	}
}

func (cb *CircuitBreaker) Allow(origin string) bool {
	cb.mu.Lock()
	defer cb.mu.Unlock()
	ep, ok := cb.endpoints[origin]
	if !ok || ep.state == BreakerClosed {
		return true
	}
	if ep.state == BreakerOpen {
		if cb.now().Sub(ep.openedAt) >= cb.cooldown {
			ep.state = BreakerHalfOpen
			return true
		}
		return false
	}
	return true
}

func (cb *CircuitBreaker) RecordSuccess(origin string) {
	cb.mu.Lock()
	defer cb.mu.Unlock()
	ep, ok := cb.endpoints[origin]
	if !ok {
		return
	}
	ep.failures = 0
	ep.state = BreakerClosed
}

func (cb *CircuitBreaker) RecordFailure(origin string) {
	cb.mu.Lock()
	defer cb.mu.Unlock()
	ep, ok := cb.endpoints[origin]
	if !ok {
		ep = &endpointState{state: BreakerClosed}
		cb.endpoints[origin] = ep
	}
	ep.failures++
	if ep.state == BreakerHalfOpen || ep.failures >= cb.threshold {
		ep.state = BreakerOpen
		ep.openedAt = cb.now()
	}
}

func (cb *CircuitBreaker) State(origin string) BreakerState {
	cb.mu.Lock()
	defer cb.mu.Unlock()
	ep, ok := cb.endpoints[origin]
	if !ok {
		return BreakerClosed
	}
	if ep.state == BreakerOpen && cb.now().Sub(ep.openedAt) >= cb.cooldown {
		return BreakerHalfOpen
	}
	return ep.state
}

func (cb *CircuitBreaker) Snapshot() map[string]BreakerState {
	cb.mu.Lock()
	defer cb.mu.Unlock()
	out := make(map[string]BreakerState, len(cb.endpoints))
	for k, ep := range cb.endpoints {
		state := ep.state
		if state == BreakerOpen && cb.now().Sub(ep.openedAt) >= cb.cooldown {
			state = BreakerHalfOpen
		}
		out[k] = state
	}
	return out
}
