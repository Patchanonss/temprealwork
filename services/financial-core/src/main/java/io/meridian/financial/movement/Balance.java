package io.meridian.financial.movement;

import io.meridian.financial.domain.DomainException;

import java.math.BigInteger;

/** Aggregated balances remain exact even if many individually valid transfers exceed a long. */
public record Balance(String currency, BigInteger pendingMinor, BigInteger availableMinor, BigInteger reservedMinor, BigInteger outstandingDisputeDebtMinor) {
    public Balance(String currency, long pendingMinor, long availableMinor, long reservedMinor) {
        this(currency, BigInteger.valueOf(pendingMinor), BigInteger.valueOf(availableMinor), BigInteger.valueOf(reservedMinor), BigInteger.ZERO);
    }

    public void requireAvailable(long amount) {
        if (availableMinor.compareTo(BigInteger.valueOf(amount)) < 0) {
            throw new DomainException("insufficient_available_funds", "Insufficient available funds", 409);
        }
    }
}
