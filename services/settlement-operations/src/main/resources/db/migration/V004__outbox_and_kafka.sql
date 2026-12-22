CREATE TABLE kafka_consumed_event (
    event_id UUID PRIMARY KEY,
    topic VARCHAR(120) NOT NULL,
    consumed_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE settlement_outbox (
    id UUID PRIMARY KEY,
    merchant_id VARCHAR(100) NOT NULL,
    event_type VARCHAR(80) NOT NULL,
    aggregate_type VARCHAR(40) NOT NULL,
    aggregate_id VARCHAR(120) NOT NULL,
    correlation_id VARCHAR(100) NOT NULL,
    payload JSONB NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_at TIMESTAMPTZ,
    dead_at TIMESTAMPTZ,
    attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_error VARCHAR(500)
);
CREATE INDEX settlement_outbox_due_idx ON settlement_outbox(next_attempt_at, occurred_at)
    WHERE published_at IS NULL AND dead_at IS NULL;
