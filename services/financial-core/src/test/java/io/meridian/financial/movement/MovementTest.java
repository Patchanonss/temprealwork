package io.meridian.financial.movement;

import io.meridian.financial.domain.DomainException;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class MovementTest {
    private Movement movement(Movement.Type type, Movement.Status status, long amount, long fee) {
        return new Movement(UUID.randomUUID(), "m", type, status, null, null, "USD", amount, fee, "APPROVE", Instant.EPOCH);
    }

    @Test
    void payoutTransitionsAndRetries() {
        assertEquals(Movement.Status.APPROVED, movement(Movement.Type.PAYOUT, Movement.Status.REQUESTED, 100, 0).approve());
        assertEquals(Movement.Status.REJECTED, movement(Movement.Type.PAYOUT, Movement.Status.APPROVED, 100, 0).reject());
        assertEquals(Movement.Status.PENDING, movement(Movement.Type.PAYOUT, Movement.Status.APPROVED, 100, 0).execute());
        assertEquals(Movement.Status.COMPLETED, movement(Movement.Type.PAYOUT, Movement.Status.COMPLETED, 100, 0).execute());
        assertThrows(DomainException.class, () -> movement(Movement.Type.PAYOUT, Movement.Status.REQUESTED, 100, 0).execute());
        assertThrows(DomainException.class, () -> movement(Movement.Type.REFUND, Movement.Status.PENDING, 100, 0).approve());
    }

    @Test
    void validatesAmountsAndAvailableBalance() {
        assertThrows(IllegalArgumentException.class, () -> movement(Movement.Type.REFUND, Movement.Status.PENDING, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> movement(Movement.Type.SETTLEMENT, Movement.Status.PENDING, 100, 101));
        Balance balance = new Balance("USD", 200, 300, 100);
        assertDoesNotThrow(() -> balance.requireAvailable(300));
        assertThrows(DomainException.class, () -> balance.requireAvailable(301));
    }
}
