package simulator

import (
	"crypto/subtle"
	"encoding/json"
	"io"
	"net/http"
	"regexp"
	"strconv"
	"sync"
)

type Receipt struct {
	EventID    string `json:"eventId"`
	Signature  string `json:"signature"`
	Timestamp  string `json:"timestamp"`
	Body       string `json:"body"`
	Attempt    int    `json:"attempt"`
	StatusCode int    `json:"statusCode"`
}

type Receiver struct {
	mu       sync.Mutex
	secret   string
	receipts map[string][]Receipt
}

var merchantPattern = regexp.MustCompile("^[A-Za-z0-9_-]{1,100}$")

func New(secret string) *Receiver {
	return &Receiver{secret: secret, receipts: make(map[string][]Receipt)}
}

func (r *Receiver) Register(mux *http.ServeMux) {
	mux.HandleFunc("POST /simulator/webhooks/{merchantId}/{mode}", r.receive)
	mux.HandleFunc("GET /simulator/webhooks/{merchantId}/received", r.list)
}

func (r *Receiver) receive(w http.ResponseWriter, request *http.Request) {
	merchant, mode := request.PathValue("merchantId"), request.PathValue("mode")
	if !merchantPattern.MatchString(merchant) || (mode != "success" && mode != "flaky" && mode != "fail") {
		http.NotFound(w, request)
		return
	}
	body, err := io.ReadAll(http.MaxBytesReader(w, request.Body, 1<<20))
	attempt, parseErr := strconv.Atoi(request.Header.Get("X-Meridian-Attempt"))
	event := request.Header.Get("X-Meridian-Event")
	if err != nil || parseErr != nil || attempt < 1 || event == "" || !json.Valid(body) {
		http.Error(w, "invalid simulated webhook", 400)
		return
	}
	status := http.StatusNoContent
	if mode == "fail" || (mode == "flaky" && attempt == 1) {
		status = http.StatusServiceUnavailable
	}
	receipt := Receipt{EventID: event, Signature: request.Header.Get("X-Meridian-Signature"),
		Timestamp: request.Header.Get("X-Meridian-Timestamp"), Body: string(body), Attempt: attempt, StatusCode: status}
	r.mu.Lock()
	existing := r.receipts[merchant]
	if len(existing) >= 1000 {
		existing = append([]Receipt(nil), existing[len(existing)-999:]...)
	}
	r.receipts[merchant] = append(existing, receipt)
	r.mu.Unlock()
	w.WriteHeader(status)
}

func (r *Receiver) list(w http.ResponseWriter, request *http.Request) {
	if subtle.ConstantTimeCompare([]byte(request.Header.Get("X-Notification-Secret")), []byte(r.secret)) != 1 {
		http.Error(w, "unauthorized", 401)
		return
	}
	r.mu.Lock()
	receipts := append([]Receipt{}, r.receipts[request.PathValue("merchantId")]...)
	r.mu.Unlock()
	w.Header().Set("Content-Type", "application/json")
	_ = json.NewEncoder(w).Encode(receipts)
}
