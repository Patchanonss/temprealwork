package io.meridian.settlement.operations;

import java.security.SecureRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class TraceContext {
    private static final Pattern TRACEPARENT = Pattern.compile("^00-([0-9a-f]{32})-([0-9a-f]{16})-([0-9a-f]{2})$");
    private static final String ZERO_TRACE_ID = "00000000000000000000000000000000";
    private static final String ZERO_SPAN_ID = "0000000000000000";
    private static final char[] HEX = "0123456789abcdef".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final ThreadLocal<Span> CURRENT = new ThreadLocal<>();

    public record Span(String traceId, String spanId, String flags, String requestId) {
        public String traceparent() {
            return "00-" + traceId + "-" + spanId + "-" + flags;
        }
    }

    private TraceContext() {}

    public static Span enter(String incomingTraceparent, String requestId) {
        Span span = parseOrCreate(incomingTraceparent, requestId);
        CURRENT.set(span);
        return span;
    }

    public static Span parseOrCreate(String incomingTraceparent, String requestId) {
        String traceId = null;
        String flags = "01";
        if (incomingTraceparent != null) {
            Matcher matcher = TRACEPARENT.matcher(incomingTraceparent.trim());
            if (matcher.matches()) {
                String candidateTrace = matcher.group(1);
                String candidateParent = matcher.group(2);
                if (!ZERO_TRACE_ID.equals(candidateTrace) && !ZERO_SPAN_ID.equals(candidateParent)) {
                    traceId = candidateTrace;
                    flags = matcher.group(3);
                }
            }
        }
        if (traceId == null) {
            traceId = randomHex(16);
        }
        return new Span(traceId, randomHex(8), flags, requestId);
    }

    public static Span current() {
        return CURRENT.get();
    }

    public static String currentTraceparent() {
        Span span = CURRENT.get();
        return span != null ? span.traceparent() : parseOrCreate(null, null).traceparent();
    }

    public static void clear() {
        CURRENT.remove();
    }

    private static String randomHex(int byteCount) {
        byte[] bytes = new byte[byteCount];
        String hex;
        do {
            RANDOM.nextBytes(bytes);
            char[] out = new char[byteCount * 2];
            for (int i = 0; i < byteCount; i++) {
                int v = bytes[i] & 0xFF;
                out[i * 2] = HEX[v >>> 4];
                out[i * 2 + 1] = HEX[v & 0x0F];
            }
            hex = new String(out);
        } while (ZERO_TRACE_ID.equals(hex) || ZERO_SPAN_ID.equals(hex));
        return hex;
    }
}
