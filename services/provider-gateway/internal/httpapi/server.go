package httpapi

import (
	"bytes"
	"context"
	"crypto/subtle"
	"encoding/json"
	"errors"
	"io"
	"log"
	"net/http"
	"time"

	"meridian.local/provider-gateway/internal/observability"
	"meridian.local/provider-gateway/internal/processor"
)

type Server struct {
	processor   *processor.Processor
	secret      string
	callbackURL string
	client      *http.Client
	faults      *FaultInjector
}

func New(p *processor.Processor, secret, callbackURL string) http.Handler {
	s := &Server{
		processor:   p,
		secret:      secret,
		callbackURL: callbackURL,
		client:      &http.Client{Timeout: 3 * time.Second},
		faults:      NewFaultInjector(),
	}
	mux := http.NewServeMux()
	mux.HandleFunc("GET /health", func(w http.ResponseWriter, r *http.Request) {
		respond(w, http.StatusOK, map[string]string{"status": "UP"})
	})
	mux.HandleFunc("GET /ready", func(w http.ResponseWriter, r *http.Request) {
		if err := s.processor.Ready(); err != nil {
			respond(w, http.StatusServiceUnavailable, map[string]string{"status": "DOWN", "code": "storage_unavailable"})
			return
		}
		respond(w, http.StatusOK, map[string]string{"status": "UP"})
	})
	mux.HandleFunc("POST /internal/v1/operations", s.operation)
	mux.HandleFunc("POST /internal/v1/transfers", s.transfer)
	mux.HandleFunc("GET /internal/v1/statements/{merchantId}", s.statement)
	mux.HandleFunc("POST /internal/v1/faults", s.setFault)
	mux.HandleFunc("DELETE /internal/v1/faults", s.clearFault)
	return observability.NewRegistry("provider-gateway").Wrap(mux)
}

func (s *Server) authorized(r *http.Request) bool {
	return subtle.ConstantTimeCompare([]byte(r.Header.Get("X-Provider-Secret")), []byte(s.secret)) == 1
}

func (s *Server) setFault(w http.ResponseWriter, r *http.Request) {
	if !s.authorized(r) {
		respond(w, http.StatusUnauthorized, map[string]string{"code": "unauthorized"})
		return
	}
	var rule FaultRule
	decoder := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096))
	decoder.DisallowUnknownFields()
	if err := decoder.Decode(&rule); err != nil || rule.Provider == "" {
		respond(w, http.StatusBadRequest, map[string]string{"code": "invalid_fault_rule"})
		return
	}
	if rule.HTTPStatus != 0 && (rule.HTTPStatus < 400 || rule.HTTPStatus > 599) {
		respond(w, http.StatusBadRequest, map[string]string{"code": "invalid_fault_rule"})
		return
	}
	if rule.LatencyMs < 0 || rule.LatencyMs > 10000 {
		respond(w, http.StatusBadRequest, map[string]string{"code": "invalid_fault_rule"})
		return
	}
	s.faults.Set(rule)
	respond(w, http.StatusOK, rule)
}

func (s *Server) clearFault(w http.ResponseWriter, r *http.Request) {
	if !s.authorized(r) {
		respond(w, http.StatusUnauthorized, map[string]string{"code": "unauthorized"})
		return
	}
	s.faults.Clear(r.URL.Query().Get("provider"))
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) operation(w http.ResponseWriter, r *http.Request) {
	if !s.authorized(r) {
		respond(w, http.StatusUnauthorized, map[string]string{"code": "unauthorized"})
		return
	}
	decoder := json.NewDecoder(http.MaxBytesReader(w, r.Body, 16384))
	decoder.DisallowUnknownFields()
	var request processor.Request
	if err := decoder.Decode(&request); err != nil {
		respond(w, http.StatusBadRequest, map[string]string{"code": "invalid_request"})
		return
	}
	if err := decoder.Decode(&struct{}{}); err != io.EOF {
		respond(w, http.StatusBadRequest, map[string]string{"code": "invalid_request"})
		return
	}
	providerName := request.Provider
	if providerName == "" {
		providerName = processor.CardSimulator
	}
	if statusCode, delay, injected := s.faults.Apply(providerName); injected {
		if delay > 0 {
			select {
			case <-time.After(delay):
			case <-r.Context().Done():
				return
			}
		}
		if statusCode >= 400 {
			respond(w, statusCode, map[string]string{"code": "injected_fault", "provider": providerName})
			return
		}
	}
	result, err := s.processor.Execute(request)
	switch {
	case errors.Is(err, processor.ErrInvalid):
		respond(w, http.StatusBadRequest, map[string]string{"code": "invalid_operation"})
	case errors.Is(err, processor.ErrConflict):
		respond(w, http.StatusConflict, map[string]string{"code": "operation_conflict"})
	case errors.Is(err, processor.ErrTimeout):
		respond(w, http.StatusServiceUnavailable, map[string]string{"code": "response_lost"})
	case err != nil:
		log.Printf("processor operation failed: %v", err)
		respond(w, http.StatusServiceUnavailable, map[string]string{"code": "processor_unavailable"})
	default:
		if request.Scenario == "DUPLICATE_CALLBACK" && s.callbackURL != "" {
			// The simulator intentionally delivers the same outcome twice before returning.
			s.callback(r.Context(), result)
			s.callback(r.Context(), result)
		}
		respond(w, http.StatusOK, result)
	}
}

func (s *Server) callback(ctx context.Context, result processor.Result) {
	body, err := json.Marshal(result)
	if err != nil {
		return
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, s.callbackURL, bytes.NewReader(body))
	if err != nil {
		log.Printf("callback request: %v", err)
		return
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("X-Provider-Secret", s.secret)
	req.Header.Set("traceparent", observability.TraceparentFromContext(ctx))
	response, err := s.client.Do(req)
	if err != nil {
		log.Printf("callback failed: %v", err)
		return
	}
	defer response.Body.Close()
	_, _ = io.Copy(io.Discard, response.Body)
	if response.StatusCode != http.StatusOK {
		log.Printf("callback response: %d", response.StatusCode)
	}
}

func respond(w http.ResponseWriter, status int, value any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	if err := json.NewEncoder(w).Encode(value); err != nil {
		log.Printf("write response: %v", err)
	}
}
