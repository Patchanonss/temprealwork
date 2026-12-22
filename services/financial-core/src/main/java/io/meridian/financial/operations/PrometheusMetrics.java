package io.meridian.financial.operations;

import org.springframework.stereotype.Component;

import java.lang.management.ManagementFactory;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.DoubleAdder;
import java.util.concurrent.atomic.LongAdder;

@Component
public class PrometheusMetrics {
    public static final String CONTENT_TYPE = "text/plain; version=0.0.4; charset=utf-8";
    private static final double[] BUCKETS = {0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1.0, 2.5, 5.0, 10.0};

    private final String service;
    private final long startedAtNanos = System.nanoTime();
    private final LongAdder inFlight = new LongAdder();
    private final ConcurrentHashMap<RequestKey, LongAdder> requestCounts = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<DurationKey, Histogram> requestDurations = new ConcurrentHashMap<>();

    private record RequestKey(String method, String route, int status) implements Comparable<RequestKey> {
        @Override
        public int compareTo(RequestKey o) {
            int c = method.compareTo(o.method);
            if (c != 0) return c;
            c = route.compareTo(o.route);
            return c != 0 ? c : Integer.compare(status, o.status);
        }
    }

    private record DurationKey(String method, String route) implements Comparable<DurationKey> {
        @Override
        public int compareTo(DurationKey o) {
            int c = method.compareTo(o.method);
            return c != 0 ? c : route.compareTo(o.route);
        }
    }

    private static final class Histogram {
        private final LongAdder[] buckets = new LongAdder[BUCKETS.length];
        private final LongAdder count = new LongAdder();
        private final DoubleAdder sum = new DoubleAdder();

        private Histogram() {
            for (int i = 0; i < buckets.length; i++) {
                buckets[i] = new LongAdder();
            }
        }

        private void observe(double seconds) {
            count.increment();
            sum.add(seconds);
            for (int i = 0; i < BUCKETS.length; i++) {
                if (seconds <= BUCKETS[i]) {
                    buckets[i].increment();
                }
            }
        }
    }

    public PrometheusMetrics() {
        this("financial-core");
    }

    public PrometheusMetrics(String service) {
        this.service = service;
    }

    public void incrementInFlight() {
        inFlight.increment();
    }

    public void decrementInFlight() {
        inFlight.decrement();
    }

    public void recordHttp(String method, String route, int status, double durationSeconds) {
        String safeMethod = method == null ? "UNKNOWN" : method;
        String safeRoute = route == null || route.isBlank() ? "unmatched" : route;
        requestCounts.computeIfAbsent(new RequestKey(safeMethod, safeRoute, status), ignored -> new LongAdder()).increment();
        requestDurations.computeIfAbsent(new DurationKey(safeMethod, safeRoute), ignored -> new Histogram()).observe(Math.max(0.0, durationSeconds));
    }

    public String render() {
        return render(Map.of(), Map.of());
    }

    public String render(Map<String, Long> queueDepths, Map<String, Double> queueOldestAgeSeconds) {
        StringBuilder out = new StringBuilder(2048);
        String svc = escape(service);

        out.append("# HELP meridian_service_info Meridian service identity.\n");
        out.append("# TYPE meridian_service_info gauge\n");
        out.append("meridian_service_info{service=\"").append(svc).append("\"} 1\n");

        out.append("# HELP meridian_http_requests_in_flight Currently executing HTTP requests.\n");
        out.append("# TYPE meridian_http_requests_in_flight gauge\n");
        out.append("meridian_http_requests_in_flight{service=\"").append(svc).append("\"} ").append(inFlight.sum()).append('\n');

        out.append("# HELP meridian_http_requests_total Total HTTP requests handled.\n");
        out.append("# TYPE meridian_http_requests_total counter\n");
        for (var entry : new TreeMap<>(requestCounts).entrySet()) {
            RequestKey k = entry.getKey();
            out.append("meridian_http_requests_total{service=\"").append(svc)
                    .append("\",method=\"").append(escape(k.method()))
                    .append("\",route=\"").append(escape(k.route()))
                    .append("\",status=\"").append(k.status())
                    .append("\"} ").append(entry.getValue().sum()).append('\n');
        }

        out.append("# HELP meridian_http_request_duration_seconds HTTP request latency histogram.\n");
        out.append("# TYPE meridian_http_request_duration_seconds histogram\n");
        for (var entry : new TreeMap<>(requestDurations).entrySet()) {
            DurationKey k = entry.getKey();
            Histogram h = entry.getValue();
            String labels = "service=\"" + svc + "\",method=\"" + escape(k.method()) + "\",route=\"" + escape(k.route()) + "\"";
            for (int i = 0; i < BUCKETS.length; i++) {
                out.append("meridian_http_request_duration_seconds_bucket{").append(labels)
                        .append(",le=\"").append(formatDouble(BUCKETS[i])).append("\"} ")
                        .append(h.buckets[i].sum()).append('\n');
            }
            out.append("meridian_http_request_duration_seconds_bucket{").append(labels)
                    .append(",le=\"+Inf\"} ").append(h.count.sum()).append('\n');
            out.append("meridian_http_request_duration_seconds_sum{").append(labels)
                    .append("} ").append(formatDouble(h.sum.sum())).append('\n');
            out.append("meridian_http_request_duration_seconds_count{").append(labels)
                    .append("} ").append(h.count.sum()).append('\n');
        }

        if (queueDepths != null && !queueDepths.isEmpty()) {
            out.append("# HELP meridian_queue_depth Current durable queue depth.\n");
            out.append("# TYPE meridian_queue_depth gauge\n");
            for (var entry : new TreeMap<>(queueDepths).entrySet()) {
                out.append("meridian_queue_depth{service=\"").append(svc)
                        .append("\",queue=\"").append(escape(entry.getKey()))
                        .append("\"} ").append(entry.getValue()).append('\n');
            }
        }

        if (queueOldestAgeSeconds != null && !queueOldestAgeSeconds.isEmpty()) {
            out.append("# HELP meridian_queue_oldest_pending_age_seconds Age in seconds of the oldest pending item in a durable queue.\n");
            out.append("# TYPE meridian_queue_oldest_pending_age_seconds gauge\n");
            for (var entry : new TreeMap<>(queueOldestAgeSeconds).entrySet()) {
                if (entry.getValue() == null) continue;
                out.append("meridian_queue_oldest_pending_age_seconds{service=\"").append(svc)
                        .append("\",queue=\"").append(escape(entry.getKey()))
                        .append("\"} ").append(formatDouble(entry.getValue())).append('\n');
            }
        }

        long heapUsed = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
        int liveThreads = ManagementFactory.getThreadMXBean().getThreadCount();
        double uptimeSeconds = (System.nanoTime() - startedAtNanos) / 1_000_000_000.0;

        out.append("# HELP jvm_memory_used_bytes Used JVM memory in bytes.\n");
        out.append("# TYPE jvm_memory_used_bytes gauge\n");
        out.append("jvm_memory_used_bytes{service=\"").append(svc).append("\",area=\"heap\"} ").append(heapUsed).append('\n');

        out.append("# HELP jvm_threads_live Live JVM thread count.\n");
        out.append("# TYPE jvm_threads_live gauge\n");
        out.append("jvm_threads_live{service=\"").append(svc).append("\"} ").append(liveThreads).append('\n');

        out.append("# HELP process_uptime_seconds Service uptime in seconds.\n");
        out.append("# TYPE process_uptime_seconds gauge\n");
        out.append("process_uptime_seconds{service=\"").append(svc).append("\"} ").append(formatDouble(uptimeSeconds)).append('\n');
        return out.toString();
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
    }

    private static String formatDouble(double v) {
        return String.format(Locale.ROOT, "%.6f", v).replaceAll("0+$", "").replaceAll("\\.$", "");
    }
}
