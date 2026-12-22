package email

import (
	"crypto/rand"
	"crypto/subtle"
	"encoding/hex"
	"encoding/json"
	"net/http"
	"sync"
	"time"
)

type Message struct {
	ID         string    `json:"id"`
	EventID    string    `json:"eventId,omitempty"`
	MerchantID string    `json:"merchantId"`
	Recipient  string    `json:"recipient"`
	Subject    string    `json:"subject"`
	Body       string    `json:"body"`
	EventType  string    `json:"eventType,omitempty"`
	SentAt     time.Time `json:"sentAt"`
}

type Simulator struct {
	secret string
	mu     sync.RWMutex
	seen   map[string]struct{}
	inbox  []Message
}

func NewSimulator(secret string) *Simulator {
	return &Simulator{
		secret: secret,
		seen:   make(map[string]struct{}),
	}
}

func (s *Simulator) Send(msg Message) (Message, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if msg.EventID != "" {
		if _, dup := s.seen[msg.EventID]; dup {
			return Message{}, false
		}
		s.seen[msg.EventID] = struct{}{}
	}
	if msg.ID == "" {
		var raw [16]byte
		_, _ = rand.Read(raw[:])
		msg.ID = hex.EncodeToString(raw[:])
	}
	if msg.SentAt.IsZero() {
		msg.SentAt = time.Now().UTC()
	}
	s.inbox = append(s.inbox, msg)
	return msg, true
}

func (s *Simulator) List(merchantID string) []Message {
	s.mu.RLock()
	defer s.mu.RUnlock()
	out := make([]Message, 0, len(s.inbox))
	for _, m := range s.inbox {
		if merchantID == "" || m.MerchantID == merchantID {
			out = append(out, m)
		}
	}
	return out
}

func (s *Simulator) Clear() {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.inbox = nil
	s.seen = make(map[string]struct{})
}

func (s *Simulator) Register(mux *http.ServeMux) {
	mux.HandleFunc("POST /internal/v1/email/send", s.handleSend)
	mux.HandleFunc("GET /simulator/emails", s.handleList)
	mux.HandleFunc("DELETE /simulator/emails", s.handleClear)
}

func (s *Simulator) authorized(r *http.Request) bool {
	return subtle.ConstantTimeCompare([]byte(r.Header.Get("X-Notification-Secret")), []byte(s.secret)) == 1
}

func (s *Simulator) handleSend(w http.ResponseWriter, r *http.Request) {
	if !s.authorized(r) {
		respondJSON(w, http.StatusUnauthorized, map[string]string{"code": "unauthorized"})
		return
	}
	var msg Message
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 16384)).Decode(&msg); err != nil ||
		msg.MerchantID == "" || msg.Recipient == "" || msg.Subject == "" {
		respondJSON(w, http.StatusBadRequest, map[string]string{"code": "invalid_email"})
		return
	}
	saved, created := s.Send(msg)
	if !created {
		respondJSON(w, http.StatusOK, map[string]string{"status": "duplicate_ignored"})
		return
	}
	respondJSON(w, http.StatusCreated, saved)
}

func (s *Simulator) handleList(w http.ResponseWriter, r *http.Request) {
	if !s.authorized(r) {
		respondJSON(w, http.StatusUnauthorized, map[string]string{"code": "unauthorized"})
		return
	}
	respondJSON(w, http.StatusOK, s.List(r.URL.Query().Get("merchantId")))
}

func (s *Simulator) handleClear(w http.ResponseWriter, r *http.Request) {
	if !s.authorized(r) {
		respondJSON(w, http.StatusUnauthorized, map[string]string{"code": "unauthorized"})
		return
	}
	s.Clear()
	w.WriteHeader(http.StatusNoContent)
}

func respondJSON(w http.ResponseWriter, status int, value any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(value)
}
