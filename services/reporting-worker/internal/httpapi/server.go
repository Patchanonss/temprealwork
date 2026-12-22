package httpapi

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"strings"

	"meridian.local/reporting-worker/internal/exports"
	"meridian.local/reporting-worker/internal/observability"
	"meridian.local/reporting-worker/internal/projection"
	"meridian.local/reporting-worker/internal/statement"
)

type Source interface {
	Fetch(context.Context, statement.Query, string) (statement.Statement, error)
}

type Server struct {
	source      Source
	jobs        *exports.Manager
	projections *projection.Store
}

func New(source Source) http.Handler {
	return NewWithOptions(source, projection.NewStore())
}

func NewWithOptions(source Source, projections *projection.Store) http.Handler {
	if projections == nil {
		projections = projection.NewStore()
	}
	s := &Server{
		source:      source,
		jobs:        exports.NewManager(source, 4),
		projections: projections,
	}
	mux := http.NewServeMux()
	mux.HandleFunc("GET /health", func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(map[string]string{"status": "UP"})
	})
	mux.HandleFunc("GET /v1/merchants/{merchantId}/reports/statement.csv", s.export)
	mux.HandleFunc("POST /v1/merchants/{merchantId}/reports/exports", s.createExportJob)
	mux.HandleFunc("GET /v1/merchants/{merchantId}/reports/exports/{jobId}", s.getExportJob)
	mux.HandleFunc("GET /v1/merchants/{merchantId}/reports/exports/{jobId}/download", s.downloadExportJob)
	mux.HandleFunc("GET /v1/merchants/{merchantId}/reports/activity-summary", s.activitySummary)
	return observability.NewRegistry("reporting-worker").Wrap(mux)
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

func (s *Server) createExportJob(w http.ResponseWriter, r *http.Request) {
	bearer := r.Header.Get("Authorization")
	if !strings.HasPrefix(bearer, "Bearer ") || len(bearer) <= 7 {
		respondError(w, 401, "unauthorized")
		return
	}
	var body struct {
		Currency string `json:"currency"`
		From     string `json:"from"`
		To       string `json:"to"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&body); err != nil {
		respondError(w, 400, "invalid_report_period")
		return
	}
	query, err := statement.ParseQuery(r.PathValue("merchantId"), body.Currency, body.From, body.To)
	if err != nil {
		respondError(w, 400, "invalid_report_period")
		return
	}
	job := s.jobs.Submit(query, bearer)
	respondJSON(w, http.StatusAccepted, job)
}

func (s *Server) getExportJob(w http.ResponseWriter, r *http.Request) {
	bearer := r.Header.Get("Authorization")
	if !strings.HasPrefix(bearer, "Bearer ") || len(bearer) <= 7 {
		respondError(w, 401, "unauthorized")
		return
	}
	job, ok := s.jobs.Get(r.PathValue("merchantId"), r.PathValue("jobId"))
	if !ok {
		respondError(w, 404, "export_job_not_found")
		return
	}
	respondJSON(w, http.StatusOK, job)
}

func (s *Server) downloadExportJob(w http.ResponseWriter, r *http.Request) {
	bearer := r.Header.Get("Authorization")
	if !strings.HasPrefix(bearer, "Bearer ") || len(bearer) <= 7 {
		respondError(w, 401, "unauthorized")
		return
	}
	job, csvBytes, ok := s.jobs.Download(r.PathValue("merchantId"), r.PathValue("jobId"))
	if !ok {
		respondError(w, 404, "export_job_not_found")
		return
	}
	if job.Status != exports.StatusCompleted {
		respondError(w, 409, "export_job_not_ready")
		return
	}
	w.Header().Set("Content-Type", "text/csv; charset=utf-8")
	w.Header().Set("Content-Disposition", fmt.Sprintf("attachment; filename=\"%s-%s-%s.csv\"", job.MerchantID, job.Currency, job.ID))
	w.Header().Set("Cache-Control", "no-store")
	_, _ = w.Write(csvBytes)
}

func (s *Server) activitySummary(w http.ResponseWriter, r *http.Request) {
	bearer := r.Header.Get("Authorization")
	if !strings.HasPrefix(bearer, "Bearer ") || len(bearer) <= 7 {
		respondError(w, 401, "unauthorized")
		return
	}
	respondJSON(w, http.StatusOK, s.projections.Summary(r.PathValue("merchantId")))
}

func respondJSON(w http.ResponseWriter, status int, value any) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(value)
}

func respondError(w http.ResponseWriter, status int, code string) {
	respondJSON(w, status, map[string]string{"code": code})
}
