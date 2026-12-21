package statement

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"time"
)

const maxRows = 10000
const maxBody = 16 << 20

var merchantPattern = regexp.MustCompile("^[A-Za-z0-9_-]{1,100}$")
var currencyPattern = regexp.MustCompile("^[A-Z]{3}$")
var uuidPattern = regexp.MustCompile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

type Query struct {
	MerchantID string
	Currency   string
	From       time.Time
	To         time.Time
}

func ParseQuery(merchant, currency, from, to string) (Query, error) {
	if !merchantPattern.MatchString(merchant) || !currencyPattern.MatchString(currency) {
		return Query{}, errors.New("valid merchant and currency required")
	}
	start, err := time.Parse(time.RFC3339Nano, from)
	if err != nil {
		return Query{}, errors.New("valid from timestamp required")
	}
	end, err := time.Parse(time.RFC3339Nano, to)
	if err != nil || !end.After(start) || end.Sub(start) > 366*24*time.Hour {
		return Query{}, errors.New("valid increasing period up to 366 days required")
	}
	return Query{MerchantID: merchant, Currency: currency, From: start, To: end}, nil
}

type Item struct {
	JournalID   string    `json:"journalId"`
	Reference   string    `json:"reference"`
	Type        string    `json:"type"`
	AmountMinor int64     `json:"amountMinor"`
	FeeMinor    int64     `json:"feeMinor"`
	OccurredAt  time.Time `json:"occurredAt"`
	PaymentID   *string   `json:"paymentId"`
}

type Statement struct {
	MerchantID string    `json:"merchantId"`
	Currency   string    `json:"currency"`
	From       time.Time `json:"from"`
	To         time.Time `json:"to"`
	Items      []Item    `json:"items"`
	NextCursor *string   `json:"nextCursor"`
}

type UpstreamError struct {
	Status int
	Code   string
}

func (e *UpstreamError) Error() string { return e.Code }

type Client struct {
	base *url.URL
	http *http.Client
}

func NewClient(base string, timeout time.Duration) (*Client, error) {
	parsed, err := url.Parse(base)
	if err != nil || parsed.Host == "" || (parsed.Scheme != "http" && parsed.Scheme != "https") ||
		parsed.User != nil || parsed.RawQuery != "" || parsed.Fragment != "" {
		return nil, errors.New("invalid financial-core URL")
	}
	return &Client{base: parsed, http: &http.Client{Timeout: timeout, CheckRedirect: func(*http.Request, []*http.Request) error {
		return http.ErrUseLastResponse
	}}}, nil
}

func (c *Client) Fetch(ctx context.Context, q Query, bearer string) (Statement, error) {
	endpoint := c.base.JoinPath("v1", "merchants", q.MerchantID, "reports", "statement")
	params := endpoint.Query()
	params.Set("currency", q.Currency)
	params.Set("from", q.From.UTC().Format(time.RFC3339Nano))
	params.Set("to", q.To.UTC().Format(time.RFC3339Nano))
	params.Set("limit", fmt.Sprint(maxRows))
	endpoint.RawQuery = params.Encode()
	request, err := http.NewRequestWithContext(ctx, http.MethodGet, endpoint.String(), nil)
	if err != nil {
		return Statement{}, err
	}
	request.Header.Set("Authorization", bearer)
	request.Header.Set("Accept", "application/json")
	response, err := c.http.Do(request)
	if err != nil {
		return Statement{}, &UpstreamError{Status: 502, Code: "report_source_unavailable"}
	}
	defer response.Body.Close()
	if response.StatusCode != http.StatusOK {
		switch response.StatusCode {
		case 400, 401, 403, 404, 409:
			var body struct {
				Code string `json:"code"`
			}
			_ = json.NewDecoder(io.LimitReader(response.Body, 4096)).Decode(&body)
			if body.Code == "" {
				body.Code = "report_source_rejected"
			}
			return Statement{}, &UpstreamError{Status: response.StatusCode, Code: body.Code}
		default:
			return Statement{}, &UpstreamError{Status: 502, Code: "report_source_unavailable"}
		}
	}
	decoder := json.NewDecoder(io.LimitReader(response.Body, maxBody))
	var report Statement
	if err = decoder.Decode(&report); err != nil {
		return Statement{}, &UpstreamError{Status: 502, Code: "invalid_report_source"}
	}
	if report.NextCursor != nil || len(report.Items) > maxRows {
		return Statement{}, &UpstreamError{Status: 422, Code: "report_period_too_large"}
	}
	if report.MerchantID != q.MerchantID || report.Currency != q.Currency || !report.To.After(report.From) {
		return Statement{}, &UpstreamError{Status: 502, Code: "invalid_report_source"}
	}
	for _, item := range report.Items {
		if !validItem(item) {
			return Statement{}, &UpstreamError{Status: 502, Code: "invalid_report_source"}
		}
	}
	return report, nil
}

func validItem(i Item) bool {
	if !uuidPattern.MatchString(i.JournalID) || !uuidPattern.MatchString(i.Reference) || i.AmountMinor <= 0 ||
		i.FeeMinor < 0 || i.OccurredAt.IsZero() || (i.PaymentID != nil && !uuidPattern.MatchString(*i.PaymentID)) {
		return false
	}
	switch i.Type {
	case "CAPTURE", "REFUND", "PAYOUT", "SETTLEMENT", "CHARGEBACK", "REVERSAL":
		return true
	default:
		return false
	}
}
