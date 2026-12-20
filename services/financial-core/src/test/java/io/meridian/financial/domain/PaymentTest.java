package io.meridian.financial.domain;

import org.junit.jupiter.api.Test;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static io.meridian.financial.domain.Payment.*;

class PaymentTest {
    private Payment created() {
        return new Payment(UUID.randomUUID(), "merchant", 1000, "USD", "APPROVE", Status.CREATED, 0, 0);
    }

    @Test
    void authorizesAndCapturesPartOfThePayment() {
        Payment payment = created();
        long authorization = payment.validate(Operation.AUTHORIZE, null);
        Payment authorized = payment.apply(Operation.AUTHORIZE, authorization, Outcome.APPROVED);
        assertEquals(Status.AUTHORIZED, authorized.status());
        assertEquals(1000, authorized.authorizedMinor());
        long amount = authorized.validate(Operation.CAPTURE, 600L);
        Payment captured = authorized.apply(Operation.CAPTURE, amount, Outcome.APPROVED);
        assertEquals(Status.CAPTURED, captured.status());
        assertEquals(600, captured.capturedMinor());
        assertThrows(DomainException.class, () -> captured.validate(Operation.CAPTURE, 100L));
    }

    @Test
    void declineAndCancellationHaveDistinctStates() {
        Payment payment = created();
        Payment declined = payment.apply(Operation.AUTHORIZE, 1000, Outcome.DECLINED);
        assertEquals(Status.DECLINED, declined.status());
        assertThrows(DomainException.class, () -> declined.validate(Operation.AUTHORIZE, null));
        Payment authorized = payment.apply(Operation.AUTHORIZE, 1000, Outcome.APPROVED);
        assertEquals(0, authorized.validate(Operation.CANCEL, null));
        Payment canceled = authorized.apply(Operation.CANCEL, 0, Outcome.APPROVED);
        assertEquals(Status.CANCELED, canceled.status());
        assertEquals(1000, canceled.authorizedMinor());
        assertThrows(DomainException.class, () -> canceled.validate(Operation.CAPTURE, 1L));
    }

    @Test
    void rejectsInvalidAmounts() {
        assertThrows(IllegalArgumentException.class, () -> new Payment(UUID.randomUUID(), "m", 0, "USD", "APPROVE", Status.CREATED, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Payment(UUID.randomUUID(), "m", 1000, "USD", "APPROVE", Status.CAPTURED, 500, 600));
        Payment authorized = created().apply(Operation.AUTHORIZE, 1000, Outcome.APPROVED);
        assertThrows(DomainException.class, () -> authorized.validate(Operation.CAPTURE, 1001L));
        assertThrows(DomainException.class, () -> authorized.validate(Operation.CAPTURE, 0L));
        assertThrows(DomainException.class, () -> authorized.validate(Operation.CAPTURE, null));
    }
}
