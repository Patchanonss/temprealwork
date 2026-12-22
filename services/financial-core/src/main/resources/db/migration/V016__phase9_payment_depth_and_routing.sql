-- Phase 9: Multi-capture, authorization expiry, reversals, 3DS/SCA challenges,
-- bounded search indexes, rule-based provider routing with failover & audit history.

ALTER TABLE payment
    DROP CONSTRAINT IF EXISTS payment_status_check;

ALTER TABLE payment
    ADD CONSTRAINT payment_status_check
        CHECK (status IN (
            'CREATED', 'REQUIRES_ACTION', 'AUTHORIZED', 'PARTIALLY_CAPTURED',
            'CAPTURED', 'REVERSED', 'EXPIRED', 'CANCELED', 'DECLINED'
        ));

ALTER TABLE payment
    ADD COLUMN IF NOT EXISTS reversed_minor BIGINT NOT NULL DEFAULT 0 CHECK (reversed_minor >= 0),
    ADD COLUMN IF NOT EXISTS auth_expires_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS capture_mode VARCHAR(20) NOT NULL DEFAULT 'SINGLE'
        CHECK (capture_mode IN ('SINGLE', 'MULTIPLE')),
    ADD COLUMN IF NOT EXISTS sca_required BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE payment
    DROP CONSTRAINT IF EXISTS payment_amount_state_consistency;

ALTER TABLE payment
    ADD CONSTRAINT payment_amount_state_consistency CHECK (
        (status IN ('CREATED', 'REQUIRES_ACTION', 'DECLINED') AND authorized_minor = 0 AND captured_minor = 0) OR
        (status = 'AUTHORIZED' AND authorized_minor = amount_minor AND captured_minor = 0) OR
        (status = 'PARTIALLY_CAPTURED' AND authorized_minor = amount_minor AND captured_minor > 0 AND captured_minor < authorized_minor) OR
        (status = 'CAPTURED' AND authorized_minor = amount_minor AND captured_minor > 0) OR
        (status = 'EXPIRED' AND authorized_minor = amount_minor AND captured_minor = 0) OR
        (status = 'REVERSED' AND authorized_minor = amount_minor AND reversed_minor = captured_minor) OR
        (status = 'CANCELED' AND captured_minor = 0)
    );

ALTER TABLE payment_command
    DROP CONSTRAINT IF EXISTS command_operation_valid;

ALTER TABLE payment_command
    ADD CONSTRAINT command_operation_valid CHECK (
        (operation IN ('CREATE', 'AUTHORIZE', 'CAPTURE') AND amount_minor > 0) OR
        (operation IN ('CANCEL', 'EXPIRE') AND amount_minor = 0) OR
        (operation = 'REVERSE' AND amount_minor >= 0)
    );

CREATE INDEX IF NOT EXISTS payment_merchant_created_id_idx
    ON payment(merchant_id, created_at DESC, id DESC);

CREATE INDEX IF NOT EXISTS payment_auth_expires_idx
    ON payment(auth_expires_at)
    WHERE status = 'AUTHORIZED' AND auth_expires_at IS NOT NULL;

CREATE TABLE IF NOT EXISTS payment_capture (
    id UUID PRIMARY KEY,
    payment_id UUID NOT NULL REFERENCES payment(id),
    command_id UUID NOT NULL UNIQUE REFERENCES payment_command(id),
    merchant_id VARCHAR(100) NOT NULL,
    amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
    currency CHAR(3) NOT NULL,
    final_capture BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS payment_capture_payment_idx
    ON payment_capture(payment_id, created_at, id);

CREATE TABLE IF NOT EXISTS payment_sca_challenge (
    id UUID PRIMARY KEY,
    payment_id UUID NOT NULL REFERENCES payment(id),
    merchant_id VARCHAR(100) NOT NULL,
    method VARCHAR(30) NOT NULL DEFAULT '3DS_CHALLENGE',
    status VARCHAR(20) NOT NULL CHECK (status IN ('PENDING', 'APPROVED', 'FAILED', 'EXPIRED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    completed_at TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS payment_sca_challenge_payment_idx
    ON payment_sca_challenge(payment_id, created_at DESC);

-- Extend provider route provider checks to include WALLET_SIMULATOR
ALTER TABLE merchant_provider_route
    DROP CONSTRAINT IF EXISTS merchant_provider_route_provider_check;
ALTER TABLE merchant_provider_route
    ADD CONSTRAINT merchant_provider_route_provider_check
        CHECK (provider IN ('CARD_SIMULATOR', 'BANK_SIMULATOR', 'WALLET_SIMULATOR'));

ALTER TABLE payment_provider_assignment
    DROP CONSTRAINT IF EXISTS payment_provider_assignment_provider_check;
ALTER TABLE payment_provider_assignment
    ADD CONSTRAINT payment_provider_assignment_provider_check
        CHECK (provider IN ('CARD_SIMULATOR', 'BANK_SIMULATOR', 'WALLET_SIMULATOR'));

-- Append-only failover record preserves strict immutability of payment_provider_assignment (V014).
CREATE TABLE IF NOT EXISTS payment_provider_failover (
    payment_id UUID PRIMARY KEY REFERENCES payment(id),
    failed_provider VARCHAR(40) NOT NULL CHECK (failed_provider IN ('CARD_SIMULATOR', 'BANK_SIMULATOR', 'WALLET_SIMULATOR')),
    provider VARCHAR(40) NOT NULL CHECK (provider IN ('CARD_SIMULATOR', 'BANK_SIMULATOR', 'WALLET_SIMULATOR')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TRIGGER immutable_payment_provider_failover BEFORE UPDATE OR DELETE ON payment_provider_failover
FOR EACH ROW EXECUTE FUNCTION reject_ledger_mutation();

CREATE TABLE IF NOT EXISTS provider_routing_rule (
    id UUID PRIMARY KEY,
    merchant_id VARCHAR(100) NOT NULL REFERENCES merchant_profile(merchant_id),
    currency CHAR(3) NOT NULL,
    priority INTEGER NOT NULL CHECK (priority >= 1 AND priority <= 1000),
    min_amount_minor BIGINT NOT NULL DEFAULT 0 CHECK (min_amount_minor >= 0),
    max_amount_minor BIGINT CHECK (max_amount_minor IS NULL OR max_amount_minor >= min_amount_minor),
    primary_provider VARCHAR(40) NOT NULL CHECK (primary_provider IN ('CARD_SIMULATOR', 'BANK_SIMULATOR', 'WALLET_SIMULATOR')),
    fallback_provider VARCHAR(40) CHECK (fallback_provider IS NULL OR fallback_provider IN ('CARD_SIMULATOR', 'BANK_SIMULATOR', 'WALLET_SIMULATOR')),
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS provider_routing_rule_lookup_idx
    ON provider_routing_rule(merchant_id, currency, priority, created_at)
    WHERE enabled = TRUE;

CREATE TABLE IF NOT EXISTS provider_route_audit (
    id UUID PRIMARY KEY,
    merchant_id VARCHAR(100) NOT NULL REFERENCES merchant_profile(merchant_id),
    currency CHAR(3) NOT NULL,
    action VARCHAR(30) NOT NULL CHECK (action IN ('ROUTE_CONFIGURED', 'RULE_CREATED', 'RULE_DELETED', 'FAILOVER_APPLIED')),
    previous_provider VARCHAR(40),
    new_provider VARCHAR(40) NOT NULL,
    fallback_provider VARCHAR(40),
    revision INTEGER,
    actor VARCHAR(120) NOT NULL DEFAULT 'operations',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS provider_route_audit_merchant_idx
    ON provider_route_audit(merchant_id, created_at DESC, id DESC);

-- Replace V004 capture accounting validator to support multi-capture and compensating reversals
-- while keeping V004 immutable and preserving exact ledger integrity and Phase 1-8 error messages.
CREATE OR REPLACE FUNCTION validate_capture_accounting() RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE
    target UUID;
    command_row payment_command%ROWTYPE;
    payment_row payment%ROWTYPE;
    entry_row journal_entry%ROWTYPE;
    debit_total NUMERIC;
    credit_total NUMERIC;
    total_captured NUMERIC;
    total_reversed NUMERIC;
BEGIN
    IF TG_TABLE_NAME = 'payment_command' THEN
        target := NEW.id;
    ELSE
        target := NEW.command_id;
    END IF;

    SELECT * INTO command_row FROM payment_command WHERE id = target;
    SELECT * INTO entry_row FROM journal_entry WHERE command_id = target;

    IF command_row.operation = 'CAPTURE' AND command_row.state = 'COMPLETED'
        AND command_row.provider_outcome = 'APPROVED' THEN
        IF entry_row.id IS NULL THEN
            RAISE EXCEPTION 'approved capture % has no journal entry', target USING ERRCODE = '23514';
        END IF;
        SELECT * INTO payment_row FROM payment WHERE id = command_row.payment_id;
        SELECT COALESCE(SUM(amount_minor) FILTER (WHERE side = 'DEBIT'), 0),
               COALESCE(SUM(amount_minor) FILTER (WHERE side = 'CREDIT'), 0)
          INTO debit_total, credit_total
          FROM journal_posting WHERE entry_id = entry_row.id;

        SELECT COALESCE(SUM(amount_minor), 0)
          INTO total_captured
          FROM payment_command
         WHERE payment_id = command_row.payment_id
           AND operation = 'CAPTURE'
           AND state = 'COMPLETED'
           AND provider_outcome = 'APPROVED';

        IF entry_row.payment_id <> command_row.payment_id
            OR entry_row.currency <> payment_row.currency
            OR payment_row.merchant_id <> command_row.merchant_id
            OR payment_row.status NOT IN ('PARTIALLY_CAPTURED', 'CAPTURED', 'REVERSED')
            OR payment_row.captured_minor <> total_captured
            OR debit_total <> command_row.amount_minor
            OR credit_total <> command_row.amount_minor THEN
            RAISE EXCEPTION 'capture % differs from its financial records', target USING ERRCODE = '23514';
        END IF;
    ELSIF command_row.operation = 'REVERSE' AND command_row.state = 'COMPLETED'
        AND command_row.provider_outcome = 'APPROVED' THEN
        SELECT * INTO payment_row FROM payment WHERE id = command_row.payment_id;
        IF command_row.amount_minor > 0 THEN
            IF entry_row.id IS NULL THEN
                RAISE EXCEPTION 'approved reversal % has no journal entry', target USING ERRCODE = '23514';
            END IF;
            SELECT COALESCE(SUM(amount_minor) FILTER (WHERE side = 'DEBIT'), 0),
                   COALESCE(SUM(amount_minor) FILTER (WHERE side = 'CREDIT'), 0)
              INTO debit_total, credit_total
              FROM journal_posting WHERE entry_id = entry_row.id;
            SELECT COALESCE(SUM(amount_minor), 0)
              INTO total_reversed
              FROM payment_command
             WHERE payment_id = command_row.payment_id
               AND operation = 'REVERSE'
               AND state = 'COMPLETED'
               AND provider_outcome = 'APPROVED';
            IF entry_row.payment_id <> command_row.payment_id
                OR entry_row.currency <> payment_row.currency
                OR payment_row.merchant_id <> command_row.merchant_id
                OR payment_row.status <> 'REVERSED'
                OR payment_row.reversed_minor <> total_reversed
                OR debit_total <> command_row.amount_minor
                OR credit_total <> command_row.amount_minor THEN
                RAISE EXCEPTION 'reversal % differs from its financial records', target USING ERRCODE = '23514';
            END IF;
        ELSIF entry_row.id IS NOT NULL THEN
            RAISE EXCEPTION 'zero-amount reversal % cannot have a journal entry', target USING ERRCODE = '23514';
        END IF;
    ELSIF entry_row.id IS NOT NULL THEN
        RAISE EXCEPTION 'journal entry belongs to a non-capture command %', target USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END;
$$;

-- Index to accelerate webhook delivery filtering by subscription, status, and created_at (NTF-502)
CREATE INDEX IF NOT EXISTS webhook_delivery_filter_idx
    ON webhook_delivery(subscription_id, status, created_at DESC, id DESC);
