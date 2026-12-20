package httpapi

import (
	"crypto/subtle"
	"encoding/json"
	"errors"
	"io"
	"log"
	"net/http"

	"meridian.local/provider-gateway/internal/processor"
)

func (s *Server) transfer(w http.ResponseWriter, r *http.Request) {
	if subtle.ConstantTimeCompare([]byte(r.Header.Get("X-Provider-Secret")), []byte(s.secret)) != 1 {
		respond(w, http.StatusUnauthorized, map[string]string{"code": "unauthorized"})
		return
	}
	decoder := json.NewDecoder(http.MaxBytesReader(w, r.Body, 16384))
	decoder.DisallowUnknownFields()
	var request processor.TransferRequest
	if err := decoder.Decode(&request); err != nil {
		respond(w, http.StatusBadRequest, map[string]string{"code": "invalid_request"})
		return
	}
	if err := decoder.Decode(&struct{}{}); err != io.EOF {
		respond(w, http.StatusBadRequest, map[string]string{"code": "invalid_request"})
		return
	}
	result, err := s.processor.Transfer(request)
	switch {
	case errors.Is(err, processor.ErrInvalid):
		respond(w, http.StatusBadRequest, map[string]string{"code": "invalid_transfer"})
	case errors.Is(err, processor.ErrConflict):
		respond(w, http.StatusConflict, map[string]string{"code": "transfer_conflict"})
	case errors.Is(err, processor.ErrTimeout):
		respond(w, http.StatusServiceUnavailable, map[string]string{"code": "response_lost"})
	case err != nil:
		log.Printf("transfer failed: %v", err)
		respond(w, http.StatusServiceUnavailable, map[string]string{"code": "processor_unavailable"})
	default:
		respond(w, http.StatusOK, result)
	}
}
