package io.meridian.financial.reporting;

import io.meridian.financial.domain.DomainException;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.time.Duration;
import static org.junit.jupiter.api.Assertions.*;

class ReportPeriodTest {
    @Test void validatesCurrencyAndPeriod() {
        Instant start=Instant.parse("2026-01-01T00:00:00Z");
        assertEquals("USD",new ReportPeriod("USD",start,start.plusSeconds(1)).currency());
        assertThrows(DomainException.class,()->new ReportPeriod("usd",start,start.plusSeconds(1)));
        assertThrows(DomainException.class,()->new ReportPeriod("USD",start,start));
        assertThrows(DomainException.class,()->new ReportPeriod("USD",start,start.plus(Duration.ofDays(367))));
        assertThrows(DomainException.class,()->new ReportPeriod("USD",start,start.plusNanos(1)));
    }
}
