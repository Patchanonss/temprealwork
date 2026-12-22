package delivery

import (
	"context"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"

	"meridian.local/notification-service/internal/observability"
)

type Sender struct {
	origins map[string]bool
	http    *http.Client
	breaker *CircuitBreaker
}

func NewSender(config string) (*Sender, error) {
	origins := make(map[string]bool)
	for _, raw := range strings.Split(config, ",") {
		u, err := url.Parse(strings.TrimSpace(raw))
		if err != nil {
			return nil, err
		}
		key, err := origin(u)
		if err != nil {
			return nil, err
		}
		origins[key] = true
	}
	return &Sender{
		origins: origins,
		http: &http.Client{Timeout: 4 * time.Second,
			CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }},
		breaker: NewCircuitBreaker(5, 15*time.Second),
	}, nil
}

func (s *Sender) Breaker() *CircuitBreaker { return s.breaker }

func (s *Sender) SetBreaker(cb *CircuitBreaker) { s.breaker = cb }

func origin(u *url.URL) (string, error) {
	if u.Hostname() == "" || u.User != nil || u.Fragment != "" || (u.Scheme != "http" && u.Scheme != "https") {
		return "", errors.New("invalid webhook origin")
	}
	port := u.Port()
	if port == "" {
		if u.Scheme == "https" {
			port = "443"
		} else {
			port = "80"
		}
	}
	return strings.ToLower(u.Scheme) + "://" + strings.ToLower(u.Hostname()) + ":" + port, nil
}

func Signature(secret, timestamp, body string) string {
	mac := hmac.New(sha256.New, []byte(secret))
	_, _ = io.WriteString(mac, timestamp+"."+body)
	return hex.EncodeToString(mac.Sum(nil))
}

func (s *Sender) Send(ctx context.Context, lease Lease) Outcome {
	result := Outcome{LeaseToken: lease.LeaseToken}
	fail := func(message string) Outcome { result.Error = &message; return result }
	target, err := url.Parse(lease.URL)
	if err != nil {
		return fail("Invalid webhook target")
	}
	key, err := origin(target)
	if err != nil || !s.origins[key] {
		return fail("Webhook origin is not allowed")
	}
	if s.breaker != nil && !s.breaker.Allow(key) {
		return fail("Webhook endpoint circuit open")
	}
	timestamp := strconv.FormatInt(time.Now().Unix(), 10)
	request, err := http.NewRequestWithContext(ctx, http.MethodPost, target.String(), strings.NewReader(lease.Body))
	if err != nil {
		return fail("Invalid webhook request")
	}
	request.Header.Set("Content-Type", "application/json")
	request.Header.Set("X-Meridian-Event", lease.EventID)
	request.Header.Set("X-Meridian-Timestamp", timestamp)
	request.Header.Set("X-Meridian-Signature", Signature(lease.SigningSecret, timestamp, lease.Body))
	request.Header.Set("X-Meridian-Attempt", strconv.Itoa(lease.AttemptNumber))
	request.Header.Set("traceparent", observability.TraceparentFromContext(ctx))
	response, err := s.http.Do(request)
	if err != nil {
		if s.breaker != nil {
			s.breaker.RecordFailure(key)
		}
		return fail("Webhook endpoint unavailable")
	}
	defer response.Body.Close()
	_, _ = io.Copy(io.Discard, io.LimitReader(response.Body, 4096))
	code := response.StatusCode
	result.StatusCode = &code
	if code < 200 || code >= 300 {
		if s.breaker != nil && code >= 500 {
			s.breaker.RecordFailure(key)
		}
		return fail("Webhook endpoint rejected delivery")
	}
	if s.breaker != nil {
		s.breaker.RecordSuccess(key)
	}
	return result
}
