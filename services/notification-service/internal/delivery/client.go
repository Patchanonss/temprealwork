package delivery

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"time"

	"meridian.local/notification-service/internal/observability"
)

type Lease struct {
	DeliveryID    string `json:"deliveryId"`
	LeaseToken    string `json:"leaseToken"`
	EventID       string `json:"eventId"`
	EventType     string `json:"eventType"`
	URL           string `json:"url"`
	SigningSecret string `json:"signingSecret"`
	Body          string `json:"body"`
	AttemptNumber int    `json:"attemptNumber"`
}

type Outcome struct {
	LeaseToken string  `json:"leaseToken"`
	StatusCode *int    `json:"statusCode"`
	Error      *string `json:"error"`
}

type Queue interface {
	Claim(context.Context, int) ([]Lease, error)
	Complete(context.Context, string, Outcome) error
}

type Client struct {
	base   *url.URL
	secret string
	http   *http.Client
}

func NewClient(raw, secret string) (*Client, error) {
	base, err := url.Parse(raw)
	if err != nil || base.Host == "" || (base.Scheme != "http" && base.Scheme != "https") || base.User != nil || base.RawQuery != "" || base.Fragment != "" || secret == "" {
		return nil, errors.New("invalid notification queue configuration")
	}
	return &Client{base: base, secret: secret, http: &http.Client{Timeout: 5 * time.Second,
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}}, nil
}

func (c *Client) Claim(ctx context.Context, limit int) ([]Lease, error) {
	var leases []Lease
	err := c.post(ctx, []string{"internal", "v1", "notifications", "claim"}, map[string]int{"limit": limit}, &leases)
	return leases, err
}

func (c *Client) Complete(ctx context.Context, id string, outcome Outcome) error {
	return c.post(ctx, []string{"internal", "v1", "notifications", id, "complete"}, outcome, nil)
}

func (c *Client) post(ctx context.Context, segments []string, body any, result any) error {
	payload, err := json.Marshal(body)
	if err != nil {
		return err
	}
	endpoint := c.base.JoinPath(segments...)
	request, err := http.NewRequestWithContext(ctx, http.MethodPost, endpoint.String(), bytes.NewReader(payload))
	if err != nil {
		return err
	}
	request.Header.Set("Content-Type", "application/json")
	request.Header.Set("X-Notification-Secret", c.secret)
	request.Header.Set("traceparent", observability.TraceparentFromContext(ctx))
	response, err := c.http.Do(request)
	if err != nil {
		return errors.New("notification queue unavailable")
	}
	defer response.Body.Close()
	if response.StatusCode != http.StatusOK {
		return fmt.Errorf("notification queue returned %d", response.StatusCode)
	}
	if result == nil {
		_, _ = io.Copy(io.Discard, io.LimitReader(response.Body, 1<<16))
		return nil
	}
	return json.NewDecoder(io.LimitReader(response.Body, 2<<20)).Decode(result)
}
