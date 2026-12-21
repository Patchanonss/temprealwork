package httpapi

import (
	"crypto/subtle"
	"errors"
	"net/http"
	"time"

	"meridian.local/provider-gateway/internal/processor"
)

func (s *Server) statement(w http.ResponseWriter, r *http.Request) {
	if subtle.ConstantTimeCompare([]byte(r.Header.Get("X-Provider-Secret")), []byte(s.secret)) != 1 {
		respond(w, http.StatusUnauthorized, map[string]string{"code": "unauthorized"})
		return
	}
	from, err := time.Parse(time.RFC3339Nano, r.URL.Query().Get("from"))
	if err != nil {
		respond(w, http.StatusBadRequest, map[string]string{"code": "invalid_statement_period"})
		return
	}
	to, err := time.Parse(time.RFC3339Nano, r.URL.Query().Get("to"))
	if err != nil {
		respond(w, http.StatusBadRequest, map[string]string{"code": "invalid_statement_period"})
		return
	}
	report, err := s.processor.Statement(r.PathValue("merchantId"), r.URL.Query().Get("currency"), from, to)
	if errors.Is(err, processor.ErrInvalid) {
		respond(w, http.StatusBadRequest, map[string]string{"code": "invalid_statement_period"})
		return
	}
	if err != nil {
		respond(w, http.StatusServiceUnavailable, map[string]string{"code": "statement_unavailable"})
		return
	}
	respond(w, http.StatusOK, report)
}
