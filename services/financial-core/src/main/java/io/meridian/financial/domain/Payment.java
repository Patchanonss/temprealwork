package io.meridian.financial.domain;

import java.util.UUID;

public record Payment(UUID id, String merchantId, long amountMinor, String currency,
                      String scenario, Status status, long authorizedMinor, long capturedMinor) {
    public enum Status { CREATED, AUTHORIZED, CAPTURED, CANCELED, DECLINED }
    public enum Operation { CREATE, AUTHORIZE, CAPTURE, CANCEL }
    public enum Outcome { APPROVED, DECLINED }

    public Payment {
        if (amountMinor <= 0 || authorizedMinor < 0 || capturedMinor < 0
                || capturedMinor > authorizedMinor || authorizedMinor > amountMinor) {
            throw new IllegalArgumentException("Invalid payment amounts");
        }
    }

    public long validate(Operation operation, Long requestedAmount) {
        return switch (operation) {
            case AUTHORIZE -> {
                require(Status.CREATED);
                yield amountMinor;
            }
            case CAPTURE -> {
                require(Status.AUTHORIZED);
                if (requestedAmount == null || requestedAmount <= 0 || requestedAmount > authorizedMinor) {
                    throw new DomainException("invalid_capture_amount", "Capture must be positive and within the authorization", 400);
                }
                yield requestedAmount;
            }
            case CANCEL -> {
                if (status != Status.CREATED && status != Status.AUTHORIZED) {
                    throw new DomainException("invalid_payment_state", "Only created or authorized payments can be canceled", 409);
                }
                yield 0;
            }
            case CREATE -> throw new IllegalArgumentException("Creation is a separate operation");
        };
    }

    public Payment apply(Operation operation, long amount, Outcome outcome) {
        if (outcome == Outcome.DECLINED) {
            return operation == Operation.AUTHORIZE ? with(Status.DECLINED, 0, 0) : this;
        }
        return switch (operation) {
            case AUTHORIZE -> with(Status.AUTHORIZED, amount, 0);
            case CAPTURE -> with(Status.CAPTURED, authorizedMinor, amount);
            case CANCEL -> with(Status.CANCELED, authorizedMinor, 0);
            case CREATE -> this;
        };
    }

    private void require(Status expected) {
        if (status != expected) {
            throw new DomainException("invalid_payment_state", "Expected " + expected + ", found " + status, 409);
        }
    }

    private Payment with(Status next, long authorized, long captured) {
        return new Payment(id, merchantId, amountMinor, currency, scenario, next, authorized, captured);
    }
}
