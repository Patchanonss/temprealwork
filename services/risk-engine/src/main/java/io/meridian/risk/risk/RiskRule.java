package io.meridian.risk.risk;

import io.meridian.risk.domain.DomainException;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

public record RiskRule(UUID id, String merchantId, String name, RuleType ruleType, String currency,
                       Long thresholdMinor, Integer velocityLimit, Integer windowSeconds,
                       List<String> values, Action action, boolean shadow, int priority,
                       boolean enabled, Instant createdAt, Instant updatedAt) {
    public enum RuleType {
        AMOUNT_LIMIT,
        VELOCITY_LIMIT,
        EXPOSURE_LIMIT,
        COUNTRY_ALLOWLIST,
        COUNTRY_DENYLIST,
        CURRENCY_DENYLIST
    }

    public enum Action { REVIEW, BLOCK }

    public RiskRule {
        if (merchantId == null || merchantId.isBlank() || name == null || name.isBlank() || name.length() > 120
                || ruleType == null || action == null) {
            throw new DomainException("invalid_risk_rule", "Merchant, name, ruleType and action required", 400);
        }
        values = values == null ? List.of() : values.stream()
                .map(v -> v.strip().toUpperCase(Locale.ROOT)).filter(v -> !v.isBlank()).distinct().toList();
        switch (ruleType) {
            case AMOUNT_LIMIT -> {
                if (thresholdMinor == null || thresholdMinor <= 0) {
                    throw new DomainException("invalid_risk_rule", "AMOUNT_LIMIT requires positive thresholdMinor", 400);
                }
            }
            case VELOCITY_LIMIT -> {
                if (velocityLimit == null || velocityLimit < 1 || windowSeconds == null || windowSeconds < 1 || windowSeconds > 86400) {
                    throw new DomainException("invalid_risk_rule", "VELOCITY_LIMIT requires velocityLimit and windowSeconds (1..86400)", 400);
                }
            }
            case EXPOSURE_LIMIT -> {
                if (thresholdMinor == null || thresholdMinor <= 0 || windowSeconds == null || windowSeconds < 1 || windowSeconds > 86400) {
                    throw new DomainException("invalid_risk_rule", "EXPOSURE_LIMIT requires thresholdMinor and windowSeconds (1..86400)", 400);
                }
            }
            case COUNTRY_ALLOWLIST, COUNTRY_DENYLIST, CURRENCY_DENYLIST -> {
                if (values.isEmpty()) {
                    throw new DomainException("invalid_risk_rule", ruleType + " requires non-empty values", 400);
                }
            }
        }
    }

    public boolean appliesToCurrency(String candidate) {
        return currency == null || currency.isBlank() || currency.equalsIgnoreCase(candidate);
    }
}
