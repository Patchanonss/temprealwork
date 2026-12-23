package io.meridian.financial.domain;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

public record Payment(UUID id, String merchantId, long amountMinor, String currency,
                      String scenario, Status status, long authorizedMinor, long capturedMinor,
                      long reversedMinor, Instant authExpiresAt, CaptureMode captureMode, boolean scaRequired) {
    public enum Status {
        CREATED, REQUIRES_ACTION, AUTHORIZED, PARTIALLY_CAPTURED, CAPTURED, REVERSED, EXPIRED, CANCELED, DECLINED
    }
    public enum Operation { CREATE, AUTHORIZE, CAPTURE, CANCEL, REVERSE, EXPIRE }
    public enum Outcome { APPROVED, DECLINED }
    public enum CaptureMode { SINGLE, MULTIPLE }

    public Payment(UUID id, String merchantId, long amountMinor, String currency,
                   String scenario, Status status, long authorizedMinor, long capturedMinor) {
        this(id, merchantId, amountMinor, currency, scenario, status, authorizedMinor, capturedMinor,
                0, null, CaptureMode.SINGLE, false);
    }

    public Payment {
        if (captureMode == null) captureMode = CaptureMode.SINGLE;
        if (authExpiresAt != null) authExpiresAt = authExpiresAt.truncatedTo(ChronoUnit.MICROS);
        if (amountMinor <= 0 || authorizedMinor < 0 || capturedMinor < 0 || reversedMinor < 0
                || capturedMinor > authorizedMinor || authorizedMinor > amountMinor
                || reversedMinor > capturedMinor) {
            throw new IllegalArgumentException("Invalid payment amounts");
        }
    }

    public long remainingCapturableMinor() {
        if (status != Status.AUTHORIZED && status != Status.PARTIALLY_CAPTURED) {
            return 0;
        }
        return authorizedMinor - capturedMinor;
    }

    public boolean isAuthorizationExpired(Instant now) {
        return status == Status.AUTHORIZED && authExpiresAt != null && !now.isBefore(authExpiresAt);
    }

    public long validate(Operation operation, Long requestedAmount) {
        return switch (operation) {
            case AUTHORIZE -> {
                if (status != Status.CREATED && status != Status.REQUIRES_ACTION) {
                    throw new DomainException("invalid_payment_state", "Expected CREATED or REQUIRES_ACTION, found " + status, 409);
                }
                yield amountMinor;
            }
            case CAPTURE -> {
                if (status == Status.EXPIRED) {
                    throw new DomainException("authorization_expired", "Authorization has expired", 409);
                }
                if (captureMode == CaptureMode.MULTIPLE) {
                    if (status != Status.AUTHORIZED && status != Status.PARTIALLY_CAPTURED) {
                        throw new DomainException("invalid_payment_state", "Expected AUTHORIZED or PARTIALLY_CAPTURED, found " + status, 409);
                    }
                    long remaining = authorizedMinor - capturedMinor;
                    if (requestedAmount == null || requestedAmount <= 0 || requestedAmount > remaining) {
                        throw new DomainException("invalid_capture_amount", "Capture must be positive and within remaining authorization", 400);
                    }
                    yield requestedAmount;
                }
                require(Status.AUTHORIZED);
                if (requestedAmount == null || requestedAmount <= 0 || requestedAmount > authorizedMinor) {
                    throw new DomainException("invalid_capture_amount", "Capture must be positive and within the authorization", 400);
                }
                yield requestedAmount;
            }
            case CANCEL -> {
                if (status != Status.CREATED && status != Status.REQUIRES_ACTION && status != Status.AUTHORIZED) {
                    throw new DomainException("invalid_payment_state", "Only created, pending-SCA, or authorized payments can be canceled", 409);
                }
                yield 0;
            }
            case REVERSE -> {
                if (status != Status.AUTHORIZED && status != Status.PARTIALLY_CAPTURED && status != Status.CAPTURED) {
                    throw new DomainException("invalid_payment_state", "Only authorized or captured payments can be reversed", 409);
                }
                yield capturedMinor - reversedMinor;
            }
            case EXPIRE -> {
                require(Status.AUTHORIZED);
                yield 0;
            }
            case CREATE -> throw new IllegalArgumentException("Creation is a separate operation");
        };
    }

    public Payment apply(Operation operation, long amount, Outcome outcome) {
        return apply(operation, amount, outcome, false, authExpiresAt);
    }

    public Payment apply(Operation operation, long amount, Outcome outcome, boolean finalCapture, Instant nextAuthExpiresAt) {
        if (outcome == Outcome.DECLINED) {
            return operation == Operation.AUTHORIZE ? with(Status.DECLINED, 0, 0, reversedMinor, null) : this;
        }
        return switch (operation) {
            case AUTHORIZE -> with(Status.AUTHORIZED, amount, 0, reversedMinor, nextAuthExpiresAt);
            case CAPTURE -> {
                long nextCaptured = Math.addExact(capturedMinor, amount);
                Status nextStatus = (captureMode == CaptureMode.MULTIPLE && !finalCapture && nextCaptured < authorizedMinor)
                        ? Status.PARTIALLY_CAPTURED
                        : Status.CAPTURED;
                yield with(nextStatus, authorizedMinor, nextCaptured, reversedMinor, authExpiresAt);
            }
            case CANCEL -> with(Status.CANCELED, authorizedMinor, capturedMinor, reversedMinor, authExpiresAt);
            case REVERSE -> with(Status.REVERSED, authorizedMinor, capturedMinor, Math.addExact(reversedMinor, amount), authExpiresAt);
            case EXPIRE -> with(Status.EXPIRED, authorizedMinor, capturedMinor, reversedMinor, authExpiresAt);
            case CREATE -> this;
        };
    }

    public Payment requireAction() {
        require(Status.CREATED);
        return with(Status.REQUIRES_ACTION, 0, 0, 0, null);
    }

    public Payment declineSca() {
        require(Status.REQUIRES_ACTION);
        return with(Status.DECLINED, 0, 0, 0, null);
    }

    private void require(Status expected) {
        if (status != expected) {
            throw new DomainException("invalid_payment_state", "Expected " + expected + ", found " + status, 409);
        }
    }

    private Payment with(Status next, long authorized, long captured, long reversed, Instant expiresAt) {
        return new Payment(id, merchantId, amountMinor, currency, scenario, next, authorized, captured,
                reversed, expiresAt, captureMode, scaRequired);
    }
}
