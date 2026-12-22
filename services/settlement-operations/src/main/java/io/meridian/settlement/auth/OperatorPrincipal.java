package io.meridian.settlement.auth;

public record OperatorPrincipal(String actorId, String email, String role, boolean legacySecret) {
    public static final String REQUEST_ATTRIBUTE = "meridian.operator.principal";
}
