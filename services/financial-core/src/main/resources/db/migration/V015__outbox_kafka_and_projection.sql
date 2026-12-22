ALTER TABLE financial_event
    ADD COLUMN kafka_published_at TIMESTAMPTZ,
    ADD COLUMN kafka_dead_at TIMESTAMPTZ,
    ADD COLUMN kafka_attempts INTEGER NOT NULL DEFAULT 0 CHECK (kafka_attempts >= 0),
    ADD COLUMN kafka_next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    ADD COLUMN kafka_last_error VARCHAR(500);

CREATE INDEX financial_event_kafka_due_idx ON financial_event(kafka_next_attempt_at, created_at)
    WHERE kafka_published_at IS NULL AND kafka_dead_at IS NULL;

ALTER TABLE movement_event
    ADD COLUMN kafka_published_at TIMESTAMPTZ,
    ADD COLUMN kafka_dead_at TIMESTAMPTZ,
    ADD COLUMN kafka_attempts INTEGER NOT NULL DEFAULT 0 CHECK (kafka_attempts >= 0),
    ADD COLUMN kafka_next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    ADD COLUMN kafka_last_error VARCHAR(500);

CREATE INDEX movement_event_kafka_due_idx ON movement_event(kafka_next_attempt_at, created_at)
    WHERE kafka_published_at IS NULL AND kafka_dead_at IS NULL;

ALTER TABLE dispute_event
    ADD COLUMN kafka_published_at TIMESTAMPTZ,
    ADD COLUMN kafka_dead_at TIMESTAMPTZ,
    ADD COLUMN kafka_attempts INTEGER NOT NULL DEFAULT 0 CHECK (kafka_attempts >= 0),
    ADD COLUMN kafka_next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    ADD COLUMN kafka_last_error VARCHAR(500);

CREATE INDEX dispute_event_kafka_due_idx ON dispute_event(kafka_next_attempt_at, created_at)
    WHERE kafka_published_at IS NULL AND kafka_dead_at IS NULL;

CREATE TABLE kafka_consumed_event (
    event_id UUID PRIMARY KEY,
    topic VARCHAR(120) NOT NULL,
    consumed_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
