package io.meridian.settlement.operations;

import io.meridian.settlement.domain.CorrelationContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

@Component
public class RequestLoggingFilter extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(RequestLoggingFilter.class);
    private static final Pattern REQUEST_ID = Pattern.compile("[A-Za-z0-9_-]{1,100}");
    private final PrometheusMetrics metrics;

    public RequestLoggingFilter(PrometheusMetrics metrics) {
        this.metrics = metrics;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String supplied = request.getHeader("X-Request-Id");
        String requestId = supplied != null && REQUEST_ID.matcher(supplied).matches() ? supplied : UUID.randomUUID().toString();
        CorrelationContext.set(requestId);
        TraceContext.Span span = TraceContext.enter(request.getHeader("traceparent"), requestId);
        response.setHeader("X-Request-Id", requestId);
        response.setHeader("traceparent", span.traceparent());
        metrics.incrementInFlight();
        long start = System.nanoTime();
        int status = 500;
        try {
            chain.doFilter(request, response);
            status = response.getStatus();
        } finally {
            metrics.decrementInFlight();
            long elapsedNanos = System.nanoTime() - start;
            Object route = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
            String routeLabel = route == null ? "unmatched" : route.toString();
            metrics.recordHttp(request.getMethod(), routeLabel, status, elapsedNanos / 1_000_000_000.0);
            log.info("http_request request_id={} trace_id={} span_id={} method={} route={} status={} duration_ms={}",
                    requestId, span.traceId(), span.spanId(), request.getMethod(), routeLabel, status, elapsedNanos / 1_000_000);
            TraceContext.clear();
            CorrelationContext.clear();
        }
    }
}
