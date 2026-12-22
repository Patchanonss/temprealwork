CREATE TABLE settlement_journal_entry (
    id UUID PRIMARY KEY,
    merchant_id VARCHAR(100) NOT NULL,
    reference_type VARCHAR(40) NOT NULL CHECK (reference_type IN (
        'CAPTURE','SETTLEMENT','RESERVE_HOLD','RESERVE_RELEASE',
        'MANUAL_HOLD','MANUAL_HOLD_RELEASE','PAYOUT','REFUND',
        'DISPUTE','ADJUSTMENT'
    )),
    reference_id VARCHAR(120) NOT NULL,
    currency CHAR(3) NOT NULL,
    description VARCHAR(500),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX settlement_journal_merchant_idx ON settlement_journal_entry(merchant_id, currency, created_at);

CREATE TABLE settlement_journal_posting (
    entry_id UUID NOT NULL REFERENCES settlement_journal_entry(id),
    line_number INTEGER NOT NULL CHECK (line_number > 0),
    account VARCHAR(180) NOT NULL,
    side VARCHAR(6) NOT NULL CHECK (side IN ('DEBIT','CREDIT')),
    amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
    PRIMARY KEY (entry_id, line_number)
);
CREATE INDEX settlement_posting_account_idx ON settlement_journal_posting(account);

CREATE OR REPLACE FUNCTION reject_settlement_journal_mutation() RETURNS TRIGGER AS $$
BEGIN
    RAISE EXCEPTION 'settlement journal entries and postings are immutable' USING ERRCODE = 'check_violation';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER settlement_journal_entry_immutable
    BEFORE UPDATE OR DELETE ON settlement_journal_entry
    FOR EACH ROW EXECUTE FUNCTION reject_settlement_journal_mutation();

CREATE TRIGGER settlement_journal_posting_immutable
    BEFORE UPDATE OR DELETE ON settlement_journal_posting
    FOR EACH ROW EXECUTE FUNCTION reject_settlement_journal_mutation();

CREATE OR REPLACE FUNCTION check_settlement_journal_balanced() RETURNS TRIGGER AS $$
DECLARE
    target_entry UUID;
    posting_count INTEGER;
    debit_total NUMERIC;
    credit_total NUMERIC;
BEGIN
    target_entry := NEW.id;
    SELECT count(*),
           COALESCE(sum(amount_minor) FILTER (WHERE side = 'DEBIT'), 0),
           COALESCE(sum(amount_minor) FILTER (WHERE side = 'CREDIT'), 0)
    INTO posting_count, debit_total, credit_total
    FROM settlement_journal_posting
    WHERE entry_id = target_entry;

    IF posting_count < 2 THEN
        RAISE EXCEPTION 'settlement journal entry % requires at least 2 postings', target_entry
            USING ERRCODE = 'check_violation';
    END IF;
    IF debit_total <> credit_total THEN
        RAISE EXCEPTION 'settlement journal entry % is unbalanced (debits=% credits=%)',
            target_entry, debit_total, credit_total USING ERRCODE = 'check_violation';
    END IF;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

CREATE CONSTRAINT TRIGGER settlement_journal_entry_balanced
    AFTER INSERT ON settlement_journal_entry
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION check_settlement_journal_balanced();

CREATE TABLE captured_payment_projection (
    payment_id UUID PRIMARY KEY,
    merchant_id VARCHAR(100) NOT NULL,
    currency CHAR(3) NOT NULL,
    captured_minor BIGINT NOT NULL CHECK (captured_minor > 0),
    refunded_minor BIGINT NOT NULL DEFAULT 0 CHECK (refunded_minor >= 0 AND refunded_minor <= captured_minor),
    settled_batch_id UUID,
    captured_at TIMESTAMPTZ NOT NULL,
    synced_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX captured_projection_merchant_idx ON captured_payment_projection(merchant_id, currency, captured_at);
