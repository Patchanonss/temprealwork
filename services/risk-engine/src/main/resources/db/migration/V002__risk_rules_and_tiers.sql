CREATE TABLE merchant_risk_tier (
    merchant_id VARCHAR(100) PRIMARY KEY,
    tier VARCHAR(20) NOT NULL CHECK (tier IN ('STANDARD','GROWTH','ENTERPRISE','HIGH_RISK')),
    amount_multiplier_bps INTEGER NOT NULL DEFAULT 10000 CHECK (amount_multiplier_bps > 0 AND amount_multiplier_bps <= 100000),
    velocity_multiplier_bps INTEGER NOT NULL DEFAULT 10000 CHECK (velocity_multiplier_bps > 0 AND velocity_multiplier_bps <= 100000),
    updated_by VARCHAR(120) NOT NULL DEFAULT 'system',
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE risk_rule (
    id UUID PRIMARY KEY,
    merchant_id VARCHAR(100) NOT NULL,
    name VARCHAR(120) NOT NULL,
    rule_type VARCHAR(30) NOT NULL CHECK (rule_type IN (
        'AMOUNT_LIMIT','VELOCITY_LIMIT','EXPOSURE_LIMIT',
        'COUNTRY_ALLOWLIST','COUNTRY_DENYLIST','CURRENCY_DENYLIST'
    )),
    currency CHAR(3),
    threshold_minor BIGINT CHECK (threshold_minor IS NULL OR threshold_minor > 0),
    velocity_limit INTEGER CHECK (velocity_limit IS NULL OR velocity_limit > 0),
    window_seconds INTEGER CHECK (window_seconds IS NULL OR (window_seconds > 0 AND window_seconds <= 86400)),
    list_values TEXT[] NOT NULL DEFAULT ARRAY[]::TEXT[],
    action VARCHAR(20) NOT NULL CHECK (action IN ('REVIEW','BLOCK')),
    shadow BOOLEAN NOT NULL DEFAULT FALSE,
    priority INTEGER NOT NULL DEFAULT 100,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (merchant_id, name)
);
CREATE INDEX risk_rule_merchant_idx ON risk_rule(merchant_id, enabled, priority);
