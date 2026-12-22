package io.meridian.financial.operations;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ObservabilityAndHealthTest {

    @Test
    void traceContextPreservesValidTraceIdAndRotatesSpanId() {
        String incoming = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
        TraceContext.Span span = TraceContext.parseOrCreate(incoming, "req-1");
        assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", span.traceId());
        assertNotEquals("00f067aa0ba902b7", span.spanId());
        assertEquals("01", span.flags());
        assertTrue(span.traceparent().matches("^00-4bf92f3577b34da6a3ce929d0e0e4736-[0-9a-f]{16}-01$"));
    }

    @Test
    void traceContextRejectsAllZeroOrMalformedTraceparent() {
        TraceContext.Span zeroTrace = TraceContext.parseOrCreate("00-00000000000000000000000000000000-00f067aa0ba902b7-01", "req-2");
        assertNotEquals("00000000000000000000000000000000", zeroTrace.traceId());
        TraceContext.Span zeroSpan = TraceContext.parseOrCreate("00-4bf92f3577b34da6a3ce929d0e0e4736-0000000000000000-01", "req-3");
        assertNotEquals("4bf92f3577b34da6a3ce929d0e0e4736", zeroSpan.traceId());
        TraceContext.Span garbage = TraceContext.parseOrCreate("not-a-traceparent", "req-4");
        assertTrue(garbage.traceparent().matches("^00-[0-9a-f]{32}-[0-9a-f]{16}-01$"));
    }

    @Test
    void requestLoggingFilterPropagatesTraceparentRecordsMetricsAndClearsThreadLocal() throws Exception {
        PrometheusMetrics metrics = new PrometheusMetrics("financial-core");
        RequestLoggingFilter filter = new RequestLoggingFilter(metrics);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/ready");
        request.addHeader("X-Request-Id", "req_test_123");
        request.addHeader("traceparent", "00-abcdef0123456789abcdef0123456789-1111222233334444-01");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/ready");
        MockHttpServletResponse response = new MockHttpServletResponse();

        final String[] insideTrace = new String[1];
        FilterChain chain = (req, res) -> {
            insideTrace[0] = TraceContext.currentTraceparent();
            ((MockHttpServletResponse) res).setStatus(200);
        };

        filter.doFilter(request, response, chain);

        assertNull(TraceContext.current());
        assertEquals("req_test_123", response.getHeader("X-Request-Id"));
        assertNotNull(insideTrace[0]);
        assertEquals(insideTrace[0], response.getHeader("traceparent"));
        assertTrue(insideTrace[0].startsWith("00-abcdef0123456789abcdef0123456789-"));

        String rendered = metrics.render();
        assertTrue(rendered.contains("meridian_service_info{service=\"financial-core\"} 1"));
        assertTrue(rendered.contains("meridian_http_requests_total{service=\"financial-core\",method=\"GET\",route=\"/ready\",status=\"200\"} 1"));
        assertTrue(rendered.contains("meridian_http_request_duration_seconds_count{service=\"financial-core\",method=\"GET\",route=\"/ready\"} 1"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void operationalHealthReportsEmptyAndPopulatedOldestPendingAgesWithoutMerchantData() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        PrometheusMetrics metrics = new PrometheusMetrics("financial-core");
        OperationalController controller = new OperationalController(jdbc, metrics);

        when(jdbc.query(startsWith("SELECT version, checksum"), any(RowMapper.class)))
                .thenReturn(List.of(new OperationalController.Migration("V001", "a".repeat(64))));
        when(jdbc.queryForObject(startsWith("SELECT count(*)"), eq(Long.class))).thenReturn(0L);
        when(jdbc.queryForObject(contains("FROM payment_command WHERE state='PENDING'"), eq(Double.class))).thenReturn(12.34567);
        when(jdbc.queryForObject(contains("FROM money_movement WHERE status='PENDING'"), eq(Double.class))).thenReturn(null);
        when(jdbc.queryForObject(contains("FROM webhook_delivery"), eq(Double.class))).thenReturn(0.0);
        when(jdbc.queryForObject(contains("FROM financial_event"), eq(Double.class))).thenReturn(null);
        when(jdbc.queryForObject(contains("FROM movement_event"), eq(Double.class))).thenReturn(4.5);

        OperationalController.Snapshot snapshot = controller.snapshot();
        assertEquals("UP", snapshot.status());
        assertEquals(12.346, snapshot.oldestPendingAgeSeconds().get("paymentCommands"));
        assertNull(snapshot.oldestPendingAgeSeconds().get("movements"));
        assertEquals(0.0, snapshot.oldestPendingAgeSeconds().get("webhookDeliveries"));
        assertNull(snapshot.oldestPendingAgeSeconds().get("paymentOutboxPending"));
        assertEquals(4.5, snapshot.oldestPendingAgeSeconds().get("settlementOutboxPending"));
        assertFalse(snapshot.oldestPendingAgeSeconds().toString().contains("merchant"));
    }

    @Test
    void metricsEndpointRemainsAvailableWhenDatabaseIsDown() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Long.class)))
                .thenThrow(new DataAccessResourceFailureException("db offline"));
        PrometheusMetrics metrics = new PrometheusMetrics("financial-core");
        OperationalController controller = new OperationalController(jdbc, metrics);

        var response = controller.metrics();
        assertEquals(200, response.getStatusCode().value());
        assertNotNull(response.getBody());
        assertTrue(response.getBody().contains("meridian_service_info{service=\"financial-core\"} 1"));
    }
}
