CREATE TABLE IF NOT EXISTS payment (
    id UUID PRIMARY KEY,
    merchant_id VARCHAR(100) NOT NULL,
    amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
    currency CHAR(3) NOT NULL,
    scenario VARCHAR(30) NOT NULL,
    status VARCHAR(20) NOT NULL CHECK (status IN ('CREATED','AUTHORIZED','CAPTURED','CANCELED','DECLINED')),
    authorized_minor BIGINT NOT NULL DEFAULT 0 CHECK (authorized_minor >= 0),
    captured_minor BIGINT NOT NULL DEFAULT 0 CHECK (captured_minor >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK (captured_minor <= authorized_minor AND authorized_minor <= amount_minor)
);
CREATE INDEX IF NOT EXISTS payment_merchant_idx ON payment(merchant_id, created_at);
CREATE TABLE IF NOT EXISTS payment_command (
    id UUID PRIMARY KEY,
    merchant_id VARCHAR(100) NOT NULL,
    idempotency_key VARCHAR(200) NOT NULL,
    payment_id UUID NOT NULL REFERENCES payment(id),
    operation VARCHAR(20) NOT NULL,
    fingerprint TEXT NOT NULL,
    amount_minor BIGINT NOT NULL,
    state VARCHAR(20) NOT NULL CHECK (state IN ('PENDING','COMPLETED')),
    result JSONB,
    provider_outcome VARCHAR(20),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    completed_at TIMESTAMPTZ,
    UNIQUE (merchant_id, idempotency_key)
);
CREATE UNIQUE INDEX IF NOT EXISTS payment_one_pending_command ON payment_command(payment_id) WHERE state = 'PENDING';
CREATE TABLE IF NOT EXISTS journal_entry (
    id UUID PRIMARY KEY,
    payment_id UUID NOT NULL REFERENCES payment(id),
    command_id UUID NOT NULL UNIQUE REFERENCES payment_command(id),
    currency CHAR(3) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE IF NOT EXISTS journal_posting (
    entry_id UUID NOT NULL REFERENCES journal_entry(id),
    line_number INTEGER NOT NULL,
    account VARCHAR(180) NOT NULL,
    side VARCHAR(6) NOT NULL CHECK (side IN ('DEBIT','CREDIT')),
    amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
    PRIMARY KEY (entry_id, line_number)
);
CREATE TABLE IF NOT EXISTS financial_event (
    id UUID PRIMARY KEY,
    payment_id UUID NOT NULL REFERENCES payment(id),
    command_id UUID NOT NULL REFERENCES payment_command(id),
    event_type VARCHAR(60) NOT NULL,
    payload JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_at TIMESTAMPTZ,
    UNIQUE (command_id, event_type)
);
CREATE INDEX IF NOT EXISTS financial_event_unpublished_idx ON financial_event(created_at) WHERE published_at IS NULL;
