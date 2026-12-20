CREATE TABLE beneficiary (
    id UUID PRIMARY KEY,
    merchant_id VARCHAR(100) NOT NULL REFERENCES merchant_profile(merchant_id),
    idempotency_key VARCHAR(200) NOT NULL,
    name VARCHAR(150) NOT NULL,
    bank_reference VARCHAR(100) NOT NULL,
    currency CHAR(3) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (merchant_id, idempotency_key)
);
CREATE TABLE money_movement (
    id UUID PRIMARY KEY,
    merchant_id VARCHAR(100) NOT NULL REFERENCES merchant_profile(merchant_id),
    idempotency_key VARCHAR(200) NOT NULL,
    fingerprint TEXT NOT NULL,
    type VARCHAR(20) NOT NULL CHECK (type IN ('REFUND','SETTLEMENT','PAYOUT')),
    status VARCHAR(20) NOT NULL CHECK (status IN ('REQUESTED','APPROVED','PENDING','COMPLETED','DECLINED','REJECTED')),
    payment_id UUID REFERENCES payment(id),
    beneficiary_id UUID REFERENCES beneficiary(id),
    currency CHAR(3) NOT NULL,
    amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
    fee_minor BIGINT NOT NULL DEFAULT 0 CHECK (fee_minor >= 0 AND fee_minor <= amount_minor),
    scenario VARCHAR(30) NOT NULL CHECK (scenario IN ('APPROVE','DECLINE','TIMEOUT_ONCE')),
    liability_account VARCHAR(180),
    initial_response JSONB,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now() + INTERVAL '30 seconds',
    attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (merchant_id,idempotency_key),
    CHECK (
       (type='REFUND' AND payment_id IS NOT NULL AND beneficiary_id IS NULL AND fee_minor=0
        AND liability_account IS NOT NULL AND status IN ('PENDING','COMPLETED','DECLINED'))
       OR (type='SETTLEMENT' AND payment_id IS NULL AND beneficiary_id IS NULL
        AND liability_account IS NULL AND status IN ('PENDING','COMPLETED'))
       OR (type='PAYOUT' AND beneficiary_id IS NOT NULL AND payment_id IS NULL AND fee_minor=0
        AND liability_account IS NOT NULL)
    )
);
CREATE INDEX movement_owner_idx ON money_movement(merchant_id, currency, created_at, id);
CREATE INDEX movement_refund_idx ON money_movement(payment_id) WHERE type='REFUND';
CREATE INDEX movement_pending_idx ON money_movement(next_attempt_at) WHERE status='PENDING';
CREATE TABLE settlement_item (
    settlement_id UUID NOT NULL REFERENCES money_movement(id),
    payment_id UUID NOT NULL UNIQUE REFERENCES payment(id),
    amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
    PRIMARY KEY (settlement_id,payment_id)
);
CREATE TABLE movement_event (
    id UUID PRIMARY KEY,
    movement_id UUID NOT NULL REFERENCES money_movement(id),
    event_type VARCHAR(60) NOT NULL,
    payload JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_at TIMESTAMPTZ,
    UNIQUE(movement_id,event_type)
);
CREATE INDEX movement_event_unpublished_idx ON movement_event(created_at) WHERE published_at IS NULL;

ALTER TABLE journal_entry ALTER COLUMN command_id DROP NOT NULL;
ALTER TABLE journal_entry ALTER COLUMN payment_id DROP NOT NULL;
ALTER TABLE journal_entry ADD COLUMN movement_id UUID UNIQUE REFERENCES money_movement(id);
ALTER TABLE journal_entry ADD CONSTRAINT journal_source CHECK (
    (command_id IS NOT NULL AND movement_id IS NULL AND payment_id IS NOT NULL)
    OR (command_id IS NULL AND movement_id IS NOT NULL)
);
-- The existing capture validator reads command_id and naturally skips NULL movement
-- sources. Preserve its trigger and extend the posting guard for the new source.
CREATE OR REPLACE FUNCTION reject_closed_journal_posting() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM journal_entry e
        LEFT JOIN payment_command c ON c.id=e.command_id
        LEFT JOIN money_movement m ON m.id=e.movement_id
        WHERE e.id=NEW.entry_id AND (c.state='PENDING' OR m.status='PENDING')
    ) THEN
        RAISE EXCEPTION 'cannot append to a completed journal entry' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE FUNCTION validate_movement_accounting() RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE
    target UUID;
    movement money_movement%ROWTYPE;
    entry journal_entry%ROWTYPE;
    debit_total NUMERIC;
    credit_total NUMERIC;
    expected NUMERIC;
BEGIN
    IF TG_TABLE_NAME='money_movement' THEN
        target := NEW.id;
    ELSE
        target := NEW.movement_id;
    END IF;
    IF target IS NULL THEN RETURN NULL; END IF;
    SELECT * INTO movement FROM money_movement WHERE id=target;
    SELECT * INTO entry FROM journal_entry WHERE movement_id=target;
    IF movement.status='COMPLETED' THEN
        IF entry.id IS NULL OR entry.currency<>movement.currency
            OR entry.payment_id IS DISTINCT FROM movement.payment_id THEN
            RAISE EXCEPTION 'movement % has no matching journal',target USING ERRCODE='23514';
        END IF;
        SELECT COALESCE(SUM(amount_minor) FILTER (WHERE side='DEBIT'),0),
               COALESCE(SUM(amount_minor) FILTER (WHERE side='CREDIT'),0)
          INTO debit_total,credit_total FROM journal_posting WHERE entry_id=entry.id;
        expected := movement.amount_minor::NUMERIC * CASE WHEN movement.type='SETTLEMENT' THEN 2 ELSE 1 END;
        IF debit_total<>expected OR credit_total<>expected THEN
            RAISE EXCEPTION 'movement % differs from accounting totals',target USING ERRCODE='23514';
        END IF;
        IF movement.type='SETTLEMENT' AND (SELECT COALESCE(SUM(amount_minor),0)
            FROM settlement_item WHERE settlement_id=target)<>movement.amount_minor THEN
            RAISE EXCEPTION 'settlement % differs from batch items',target USING ERRCODE='23514';
        END IF;
    ELSIF entry.id IS NOT NULL THEN
        RAISE EXCEPTION 'unfinished movement % has a journal',target USING ERRCODE='23514';
    END IF;
    RETURN NULL;
END;
$$;
CREATE CONSTRAINT TRIGGER movement_accounting
AFTER INSERT OR UPDATE ON money_movement DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW EXECUTE FUNCTION validate_movement_accounting();
CREATE CONSTRAINT TRIGGER journal_movement_accounting
AFTER INSERT ON journal_entry DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW EXECUTE FUNCTION validate_movement_accounting();
CREATE INDEX journal_posting_account_idx ON journal_posting(account,entry_id);
