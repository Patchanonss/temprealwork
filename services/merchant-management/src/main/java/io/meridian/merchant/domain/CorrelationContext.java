package io.meridian.merchant.domain;

import java.util.UUID;

public final class CorrelationContext {
    private static final ThreadLocal<String> REQUEST_ID = new ThreadLocal<>();

    private CorrelationContext() {}

    public static void set(String id) {
        REQUEST_ID.set(id);
    }

    public static String current() {
        String id = REQUEST_ID.get();
        return id == null || id.isBlank() ? UUID.randomUUID().toString() : id;
    }

    public static void clear() {
        REQUEST_ID.remove();
    }
}
