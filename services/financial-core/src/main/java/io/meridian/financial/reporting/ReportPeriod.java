package io.meridian.financial.reporting;

import io.meridian.financial.domain.DomainException;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Currency;

public record ReportPeriod(String currency,Instant from,Instant to) {
    public ReportPeriod {
        try {
            if (currency==null || !currency.matches("[A-Z]{3}") || Currency.getInstance(currency).getDefaultFractionDigits()<0) throw new IllegalArgumentException();
        } catch (IllegalArgumentException e) { throw invalid("Valid currency required"); }
        if (from==null || to==null || !to.isAfter(from) || Duration.between(from,to).compareTo(Duration.ofDays(366))>0) {
            throw invalid("Period must be increasing and at most 366 days");
        }
        from=from.truncatedTo(ChronoUnit.MICROS);
        to=to.truncatedTo(ChronoUnit.MICROS);
        if (!to.isAfter(from)) throw invalid("Report period is too short");
    }

    private static DomainException invalid(String message) { return new DomainException("invalid_report_period",message,400); }
}
