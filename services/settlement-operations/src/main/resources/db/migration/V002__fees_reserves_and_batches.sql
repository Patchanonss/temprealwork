CREATE TABLE fee_schedule (
    id UUID PRIMARY KEY,
    merchant_id VARCHAR(100) NOT NULL,
    currency CHAR(3) NOT NULL,
    interchange_bps INTEGER NOT NULL CHECK (interchange_bps >= 0 AND interchange_bps <= 5000),
    processing_bps INTEGER NOT NULL CHECK (processing_bps >= 0 AND processing_bps <= 5000),
    fixed_fee_minor BIGINT NOT NULL DEFAULT 0 CHECK (fixed_fee_minor >= 0),
    monthly_volume_threshold_minor BIGINT NOT NULL DEFAULT 0 CHECK (monthly_volume_threshold_minor >= 0),
    updated_by VARCHAR(120) NOT NULL DEFAULT 'system',
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (merchant_id, currency, monthly_volume_threshold_minor)
);
CREATE INDEX fee_schedule_lookup_idx ON fee_schedule(merchant_id, currency, monthly_volume_threshold_minor DESC);

CREATE TABLE reserve_policy (
    merchant_id VARCHAR(100) NOT NULL,
    currency CHAR(3) NOT NULL,
    reserve_bps INTEGER NOT NULL CHECK (reserve_bps >= 0 AND reserve_bps <= 10000),
    hold_days INTEGER NOT NULL CHECK (hold_days >= 0 AND hold_days <= 365),
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    updated_by VARCHAR(120) NOT NULL DEFAULT 'system',
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (merchant_id, currency)
);

CREATE TABLE settlement_schedule (
    merchant_id VARCHAR(100) NOT NULL,
    currency CHAR(3) NOT NULL,
    cutoff_minutes INTEGER NOT NULL CHECK (cutoff_minutes >= 1 AND cutoff_minutes <= 1440),
    min_batch_minor BIGINT NOT NULL DEFAULT 1 CHECK (min_batch_minor > 0),
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    last_run_at TIMESTAMPTZ,
    next_run_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_by VARCHAR(120) NOT NULL DEFAULT 'system',
    PRIMARY KEY (merchant_id, currency)
);

CREATE TABLE settlement_batch (
    id UUID PRIMARY KEY,
    merchant_id VARCHAR(100) NOT NULL,
    idempotency_key VARCHAR(200) NOT NULL,
    currency CHAR(3) NOT NULL,
    trigger_type VARCHAR(20) NOT NULL CHECK (trigger_type IN ('MANUAL','SCHEDULED')),
    payment_count INTEGER NOT NULL CHECK (payment_count > 0),
    gross_minor BIGINT NOT NULL CHECK (gross_minor > 0),
    interchange_fee_minor BIGINT NOT NULL DEFAULT 0 CHECK (interchange_fee_minor >= 0),
    processing_fee_minor BIGINT NOT NULL DEFAULT 0 CHECK (processing_fee_minor >= 0),
    fixed_fee_minor BIGINT NOT NULL DEFAULT 0 CHECK (fixed_fee_minor >= 0),
    total_fee_minor BIGINT NOT NULL CHECK (total_fee_minor >= 0 AND total_fee_minor <= gross_minor),
    reserve_minor BIGINT NOT NULL DEFAULT 0 CHECK (reserve_minor >= 0),
    debt_recovery_minor BIGINT NOT NULL DEFAULT 0 CHECK (debt_recovery_minor >= 0),
    net_available_minor BIGINT NOT NULL CHECK (net_available_minor >= 0),
    journal_entry_id UUID REFERENCES settlement_journal_entry(id),
    status VARCHAR(20) NOT NULL CHECK (status IN ('COMPLETED')),
    triggered_by VARCHAR(120) NOT NULL DEFAULT 'system',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (merchant_id, idempotency_key),
    CHECK (interchange_fee_minor + processing_fee_minor + fixed_fee_minor = total_fee_minor),
    CHECK (total_fee_minor + reserve_minor + debt_recovery_minor + net_available_minor = gross_minor)
);
CREATE INDEX settlement_batch_merchant_idx ON settlement_batch(merchant_id, created_at DESC);

CREATE TABLE settlement_batch_item (
    batch_id UUID NOT NULL REFERENCES settlement_batch(id),
    payment_id UUID NOT NULL UNIQUE REFERENCES captured_payment_projection(payment_id),
    amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
    PRIMARY KEY (batch_id, payment_id)
);

CREATE TABLE rolling_reserve (
    id UUID PRIMARY KEY,
    merchant_id VARCHAR(100) NOT NULL,
    batch_id UUID NOT NULL REFERENCES settlement_batch(id),
    currency CHAR(3) NOT NULL,
    amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
    hold_days INTEGER NOT NULL CHECK (hold_days >= 0),
    status VARCHAR(20) NOT NULL CHECK (status IN ('HELD','RELEASED')),
    release_at TIMESTAMPTZ NOT NULL,
    hold_journal_id UUID REFERENCES settlement_journal_entry(id),
    release_journal_id UUID REFERENCES settlement_journal_entry(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    released_at TIMESTAMPTZ,
    CHECK ((status = 'HELD' AND released_at IS NULL AND release_journal_id IS NULL)
        OR (status = 'RELEASED' AND released_at IS NOT NULL AND release_journal_id IS NOT NULL))
);
CREATE INDEX rolling_reserve_due_idx ON rolling_reserve(status, release_at);
CREATE INDEX rolling_reserve_merchant_idx ON rolling_reserve(merchant_id, created_at DESC);

CREATE TABLE manual_hold (
    id UUID PRIMARY KEY,
    merchant_id VARCHAR(100) NOT NULL,
    currency CHAR(3) NOT NULL,
    amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
    reason VARCHAR(500) NOT NULL,
    status VARCHAR(20) NOT NULL CHECK (status IN ('ACTIVE','RELEASED')),
    placed_by VARCHAR(120) NOT NULL,
    released_by VARCHAR(120),
    release_reason VARCHAR(500),
    hold_journal_id UUID REFERENCES settlement_journal_entry(id),
    release_journal_id UUID REFERENCES settlement_journal_entry(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    released_at TIMESTAMPTZ,
    CHECK ((status = 'ACTIVE' AND released_at IS NULL AND release_journal_id IS NULL)
        OR (status = 'RELEASED' AND released_at IS NOT NULL AND release_journal_id IS NOT NULL))
);
CREATE INDEX manual_hold_merchant_idx ON manual_hold(merchant_id, status, created_at DESC);
