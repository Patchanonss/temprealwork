package io.meridian.financial.reconciliation;

import io.meridian.financial.reporting.FinancialActivity;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class StatementMatcherTest {
    @Test void detectsMismatchDuplicateUnknownAndMissing() {
        UUID first=UUID.randomUUID(),missing=UUID.randomUUID(),unknown=UUID.randomUUID();
        var type=FinancialActivity.Type.SETTLEMENT;
        var expected=List.of(new FinancialActivity(UUID.randomUUID(),first,type,1000,20,Instant.EPOCH,null),
                new FinancialActivity(UUID.randomUUID(),missing,type,500,0,Instant.EPOCH,null));
        var lines=List.of(new StatementMatcher.Line("1",type,first,900,30),
                new StatementMatcher.Line("2",type,first,1000,20),
                new StatementMatcher.Line("3",type,unknown,50,0));
        var result=new StatementMatcher().match(expected,lines);
        assertEquals(5,result.exceptionCount());
        assertEquals(List.of(StatementMatcher.ExceptionType.AMOUNT_MISMATCH,StatementMatcher.ExceptionType.FEE_MISMATCH),
                result.lines().get(0).issues().stream().map(StatementMatcher.Issue::type).toList());
        assertEquals(StatementMatcher.ExceptionType.DUPLICATE_REFERENCE,result.lines().get(1).issues().get(0).type());
        assertEquals(StatementMatcher.ExceptionType.UNKNOWN_REFERENCE,result.lines().get(2).issues().get(0).type());
        assertEquals(StatementMatcher.ExceptionType.MISSING_PROVIDER,result.missing().get(0).type());
        assertEquals(0,new StatementMatcher().match(List.of(expected.get(0)),List.of(new StatementMatcher.Line("ok",type,first,1000,20))).exceptionCount());
    }
}
