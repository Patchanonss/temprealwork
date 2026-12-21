package httpapi

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"strings"

	"meridian.local/reporting-worker/internal/statement"
)

type Source interface {
	Fetch(context.Context, statement.Query, string) (statement.Statement, error)
}

type Server struct{ source Source }

func New(source Source) http.Handler {
	s := &Server{source: source}
	mux := http.NewServeMux()
	mux.HandleFunc("GET /health", func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(map[string]string{"status": "UP"})
	})
	mux.HandleFunc("GET /v1/merchants/{merchantId}/reports/statement.csv", s.export)
	return mux
}

func (s *Server) export(w http.ResponseWriter, r *http.Request) {
	bearer := r.Header.Get("Authorization")
	if !strings.HasPrefix(bearer, "Bearer ") || len(bearer) <= 7 {
		respondError(w, 401, "unauthorized")
		return
	}
	query, err := statement.ParseQuery(r.PathValue("merchantId"), r.URL.Query().Get("currency"), r.URL.Query().Get("from"), r.URL.Query().Get("to"))
	if err != nil {
		respondError(w, 400, "invalid_report_period")
		return
	}
	report, err := s.source.Fetch(r.Context(), query, bearer)
	if err != nil {
		var upstream *statement.UpstreamError
		if errors.As(err, &upstream) {
			respondError(w, upstream.Status, upstream.Code)
			return
		}
		respondError(w, 502, "report_source_unavailable")
		return
	}
	// Generate the complete bounded export before writing headers, so an upstream
	// or serialization failure never presents a partial CSV as a successful report.
	var output bytes.Buffer
	if err = statement.WriteCSV(&output, report); err != nil {
		respondError(w, 500, "report_encoding_failed")
		return
	}
	w.Header().Set("Content-Type", "text/csv; charset=utf-8")
	w.Header().Set("Content-Disposition", fmt.Sprintf("attachment; filename=\"%s-%s-statement.csv\"", query.MerchantID, query.Currency))
	w.Header().Set("Cache-Control", "no-store")
	_, _ = w.Write(output.Bytes())
}

func respondError(w http.ResponseWriter, status int, code string) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(map[string]string{"code": code})
}
