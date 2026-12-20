ALTER TABLE payment_command
    ADD COLUMN attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    ADD COLUMN next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now() + INTERVAL '30 seconds';

CREATE INDEX pending_recovery_idx ON payment_command(next_attempt_at, created_at)
    WHERE state = 'PENDING';
