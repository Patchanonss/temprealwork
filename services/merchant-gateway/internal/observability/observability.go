package observability

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"fmt"
	"log/slog"
	"net/http"
	"regexp"
	"runtime"
	"sort"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

const ContentType = "text/plain; version=0.0.4; charset=utf-8"

var (
	traceparentPattern = regexp.MustCompile(`^00-([0-9a-f]{32})-([0-9a-f]{16})-([0-9a-f]{2})$`)
	uuidSegment        = regexp.MustCompile(`^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$`)
	hexSegment         = regexp.MustCompile(`^[0-9a-fA-F]{16,}$`)
	buckets            = []float64{0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1.0, 2.5, 5.0, 10.0}
)

type traceKey struct{}

type Span struct {
	TraceID string
	SpanID  string
	Flags   string
}

func (s Span) Traceparent() string {
	return "00-" + s.TraceID + "-" + s.SpanID + "-" + s.Flags
}

func ParseOrCreate(incoming string) Span {
	traceID := ""
	flags := "01"
	if m := traceparentPattern.FindStringSubmatch(strings.TrimSpace(incoming)); len(m) == 4 {
		if m[1] != "00000000000000000000000000000000" && m[2] != "0000000000000000" {
			traceID = m[1]
			flags = m[3]
		}
	}
	if traceID == "" {
		traceID = randomHex(16)
	}
	return Span{TraceID: traceID, SpanID: randomHex(8), Flags: flags}
}

func ContextWithSpan(ctx context.Context, span Span) context.Context {
	return context.WithValue(ctx, traceKey{}, span)
}

func TraceparentFromContext(ctx context.Context) string {
	if ctx != nil {
		if span, ok := ctx.Value(traceKey{}).(Span); ok && span.TraceID != "" && span.SpanID != "" {
			return span.Traceparent()
		}
	}
	return ParseOrCreate("").Traceparent()
}

func randomHex(byteCount int) string {
	buf := make([]byte, byteCount)
	for {
		_, _ = rand.Read(buf)
		out := hex.EncodeToString(buf)
		if strings.Trim(out, "0") != "" {
			return out
		}
	}
}

func NormalizeRoute(path string) string {
	if path == "" || path == "/" {
		return "/"
	}
	parts := strings.Split(path, "/")
	for i, part := range parts {
		if part == "" {
			continue
		}
		if uuidSegment.MatchString(part) || hexSegment.MatchString(part) {
			parts[i] = "{id}"
			continue
		}
		if i > 0 && (parts[i-1] == "merchants" || parts[i-1] == "payments" || parts[i-1] == "exports" || parts[i-1] == "statements") &&
			part != "expire-stale" && part != "sessions" && part != "current" {
			parts[i] = "{id}"
		}
	}
	return strings.Join(parts, "/")
}

type requestKey struct {
	method string
	route  string
	status int
}

type durationKey struct {
	method string
	route  string
}

type histogram struct {
	buckets []uint64
	count   uint64
	sum     float64
}

type Registry struct {
	service   string
	startedAt time.Time
	inFlight  atomic.Int64
	mu        sync.RWMutex
	counts    map[requestKey]uint64
	durations map[durationKey]*histogram
}

func NewRegistry(service string) *Registry {
	return &Registry{
		service:   service,
		startedAt: time.Now(),
		counts:    make(map[requestKey]uint64),
		durations: make(map[durationKey]*histogram),
	}
}

func (r *Registry) IncInFlight() { r.inFlight.Add(1) }
func (r *Registry) DecInFlight() { r.inFlight.Add(-1) }

func (r *Registry) RecordHTTP(method, route string, status int, duration time.Duration) {
	if method == "" {
		method = "UNKNOWN"
	}
	if route == "" {
		route = "unmatched"
	}
	secs := duration.Seconds()
	if secs < 0 {
		secs = 0
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	r.counts[requestKey{method: method, route: route, status: status}]++
	dk := durationKey{method: method, route: route}
	h, ok := r.durations[dk]
	if !ok {
		h = &histogram{buckets: make([]uint64, len(buckets))}
		r.durations[dk] = h
	}
	h.count++
	h.sum += secs
	for i, b := range buckets {
		if secs <= b {
			h.buckets[i]++
		}
	}
}

func (r *Registry) Render() string {
	var b strings.Builder
	svc := escapeLabel(r.service)

	b.WriteString("# HELP meridian_service_info Meridian service identity.\n")
	b.WriteString("# TYPE meridian_service_info gauge\n")
	fmt.Fprintf(&b, "meridian_service_info{service=\"%s\"} 1\n", svc)

	b.WriteString("# HELP meridian_http_requests_in_flight Currently executing HTTP requests.\n")
	b.WriteString("# TYPE meridian_http_requests_in_flight gauge\n")
	fmt.Fprintf(&b, "meridian_http_requests_in_flight{service=\"%s\"} %d\n", svc, r.inFlight.Load())

	r.mu.RLock()
	reqKeys := make([]requestKey, 0, len(r.counts))
	for k := range r.counts {
		reqKeys = append(reqKeys, k)
	}
	sort.Slice(reqKeys, func(i, j int) bool {
		if reqKeys[i].method != reqKeys[j].method {
			return reqKeys[i].method < reqKeys[j].method
		}
		if reqKeys[i].route != reqKeys[j].route {
			return reqKeys[i].route < reqKeys[j].route
		}
		return reqKeys[i].status < reqKeys[j].status
	})
	b.WriteString("# HELP meridian_http_requests_total Total HTTP requests handled.\n")
	b.WriteString("# TYPE meridian_http_requests_total counter\n")
	for _, k := range reqKeys {
		fmt.Fprintf(&b, "meridian_http_requests_total{service=\"%s\",method=\"%s\",route=\"%s\",status=\"%d\"} %d\n",
			svc, escapeLabel(k.method), escapeLabel(k.route), k.status, r.counts[k])
	}

	durKeys := make([]durationKey, 0, len(r.durations))
	for k := range r.durations {
		durKeys = append(durKeys, k)
	}
	sort.Slice(durKeys, func(i, j int) bool {
		if durKeys[i].method != durKeys[j].method {
			return durKeys[i].method < durKeys[j].method
		}
		return durKeys[i].route < durKeys[j].route
	})
	b.WriteString("# HELP meridian_http_request_duration_seconds HTTP request latency histogram.\n")
	b.WriteString("# TYPE meridian_http_request_duration_seconds histogram\n")
	for _, k := range durKeys {
		h := r.durations[k]
		labels := fmt.Sprintf("service=\"%s\",method=\"%s\",route=\"%s\"", svc, escapeLabel(k.method), escapeLabel(k.route))
		for i, bound := range buckets {
			fmt.Fprintf(&b, "meridian_http_request_duration_seconds_bucket{%s,le=\"%s\"} %d\n",
				labels, strconv.FormatFloat(bound, 'f', -1, 64), h.buckets[i])
		}
		fmt.Fprintf(&b, "meridian_http_request_duration_seconds_bucket{%s,le=\"+Inf\"} %d\n", labels, h.count)
		fmt.Fprintf(&b, "meridian_http_request_duration_seconds_sum{%s} %s\n", labels, strconv.FormatFloat(h.sum, 'f', 6, 64))
		fmt.Fprintf(&b, "meridian_http_request_duration_seconds_count{%s} %d\n", labels, h.count)
	}
	r.mu.RUnlock()

	var mem runtime.MemStats
	runtime.ReadMemStats(&mem)
	b.WriteString("# HELP go_goroutines Number of goroutines.\n")
	b.WriteString("# TYPE go_goroutines gauge\n")
	fmt.Fprintf(&b, "go_goroutines{service=\"%s\"} %d\n", svc, runtime.NumGoroutine())

	b.WriteString("# HELP go_memstats_alloc_bytes Number of bytes allocated and still in use.\n")
	b.WriteString("# TYPE go_memstats_alloc_bytes gauge\n")
	fmt.Fprintf(&b, "go_memstats_alloc_bytes{service=\"%s\"} %d\n", svc, mem.Alloc)

	b.WriteString("# HELP process_uptime_seconds Service uptime in seconds.\n")
	b.WriteString("# TYPE process_uptime_seconds gauge\n")
	fmt.Fprintf(&b, "process_uptime_seconds{service=\"%s\"} %s\n", svc, strconv.FormatFloat(time.Since(r.startedAt).Seconds(), 'f', 3, 64))
	return b.String()
}

func (r *Registry) ServeMetrics(w http.ResponseWriter, _ *http.Request) {
	w.Header().Set("Content-Type", ContentType)
	w.WriteHeader(http.StatusOK)
	_, _ = w.Write([]byte(r.Render()))
}

type statusRecorder struct {
	http.ResponseWriter
	status int
}

func (sr *statusRecorder) WriteHeader(code int) {
	sr.status = code
	sr.ResponseWriter.WriteHeader(code)
}

func (r *Registry) Wrap(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, req *http.Request) {
		span := ParseOrCreate(req.Header.Get("traceparent"))
		w.Header().Set("traceparent", span.Traceparent())
		req = req.WithContext(ContextWithSpan(req.Context(), span))

		if req.Method == http.MethodGet && req.URL.Path == "/metrics" {
			r.ServeMetrics(w, req)
			return
		}

		r.IncInFlight()
		start := time.Now()
		rec := &statusRecorder{ResponseWriter: w, status: http.StatusOK}
		defer func() {
			r.DecInFlight()
			elapsed := time.Since(start)
			route := NormalizeRoute(req.URL.Path)
			r.RecordHTTP(req.Method, route, rec.status, elapsed)
			slog.Info("http_request", "service", r.service, "trace_id", span.TraceID, "span_id", span.SpanID,
				"method", req.Method, "route", route, "status", rec.status, "duration_ms", elapsed.Milliseconds())
		}()
		next.ServeHTTP(rec, req)
	})
}

func escapeLabel(value string) string {
	value = strings.ReplaceAll(value, `\`, `\\`)
	value = strings.ReplaceAll(value, `"`, `\"`)
	return strings.ReplaceAll(value, "\n", `\n`)
}
