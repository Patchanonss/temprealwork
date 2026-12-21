package io.meridian.financial.reconciliation;

import io.meridian.financial.reporting.FinancialActivity;

import java.util.*;

public final class StatementMatcher {
    public enum ExceptionType { UNKNOWN_REFERENCE,DUPLICATE_REFERENCE,AMOUNT_MISMATCH,FEE_MISMATCH,MISSING_PROVIDER }
    public record Line(String lineId,FinancialActivity.Type type,UUID reference,long amountMinor,long feeMinor) {
        FinancialActivity.Key key() { return new FinancialActivity.Key(type,reference); }
    }
    public record Issue(ExceptionType type,FinancialActivity.Type activityType,UUID reference,Long expectedMinor,Long actualMinor) {}
    public record Match(Line line,FinancialActivity expected,List<Issue> issues) {}
    public record Result(List<Match> lines,List<Issue> missing) {
        public int exceptionCount() { return missing.size()+lines.stream().mapToInt(m->m.issues().size()).sum(); }
    }

    public Result match(List<FinancialActivity> expected,List<Line> actual) {
        Map<FinancialActivity.Key,FinancialActivity> lookup=new LinkedHashMap<>();
        for (var activity:expected) {
            if (lookup.put(activity.key(),activity)!=null) throw new IllegalStateException("Duplicate internal activity identity");
        }
        Set<FinancialActivity.Key> seen=new HashSet<>();
        List<Match> lines=new ArrayList<>();
        for (Line line:actual) {
            FinancialActivity expectedItem=lookup.get(line.key());
            List<Issue> issues=new ArrayList<>();
            if (!seen.add(line.key())) {
                issues.add(issue(ExceptionType.DUPLICATE_REFERENCE,line,expectedItem==null?null:expectedItem.amountMinor(),line.amountMinor()));
            }
            if (expectedItem==null) {
                issues.add(issue(ExceptionType.UNKNOWN_REFERENCE,line,null,line.amountMinor()));
            } else {
                if (expectedItem.amountMinor()!=line.amountMinor()) {
                    issues.add(issue(ExceptionType.AMOUNT_MISMATCH,line,expectedItem.amountMinor(),line.amountMinor()));
                }
                if (expectedItem.feeMinor()!=line.feeMinor()) {
                    issues.add(issue(ExceptionType.FEE_MISMATCH,line,expectedItem.feeMinor(),line.feeMinor()));
                }
            }
            lines.add(new Match(line,expectedItem,List.copyOf(issues)));
        }
        List<Issue> missing=new ArrayList<>();
        for (var activity:expected) {
            if (!seen.contains(activity.key())) {
                missing.add(new Issue(ExceptionType.MISSING_PROVIDER,activity.type(),activity.reference(),activity.amountMinor(),null));
            }
        }
        return new Result(List.copyOf(lines),List.copyOf(missing));
    }

    private Issue issue(ExceptionType type,Line line,Long expected,Long actual) {
        return new Issue(type,line.type(),line.reference(),expected,actual);
    }
}
