CREATE TABLE dispute_case (
    id UUID PRIMARY KEY,
    merchant_id VARCHAR(100) NOT NULL REFERENCES merchant_profile(merchant_id),
    payment_id UUID NOT NULL REFERENCES payment(id),
    provider_reference VARCHAR(150) NOT NULL,
    currency CHAR(3) NOT NULL,
    amount_minor BIGINT NOT NULL CHECK (amount_minor>0),
    reason VARCHAR(100) NOT NULL,
    deadline TIMESTAMPTZ NOT NULL,
    status VARCHAR(25) NOT NULL CHECK (status IN ('OPEN','EVIDENCE_SUBMITTED','WON','LOST')),
    charged_pending_minor BIGINT NOT NULL CHECK (charged_pending_minor>=0),
    charged_available_minor BIGINT NOT NULL CHECK (charged_available_minor>=0),
    charged_debt_minor BIGINT NOT NULL CHECK (charged_debt_minor>=0),
    resolution_reason VARCHAR(500),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE(merchant_id,provider_reference),
    CHECK (charged_pending_minor::NUMERIC+charged_available_minor+charged_debt_minor=amount_minor)
);
CREATE INDEX dispute_payment_idx ON dispute_case(payment_id);
CREATE INDEX dispute_queue_idx ON dispute_case(merchant_id,status,deadline);
CREATE TABLE dispute_evidence (
    id UUID PRIMARY KEY,
    dispute_id UUID NOT NULL REFERENCES dispute_case(id),
    reference VARCHAR(150) NOT NULL,
    description VARCHAR(2000) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE(dispute_id,reference)
);
CREATE TABLE dispute_event (
    id UUID PRIMARY KEY,
    dispute_id UUID NOT NULL REFERENCES dispute_case(id),
    event_type VARCHAR(40) NOT NULL,
    reason VARCHAR(500),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE(dispute_id,event_type)
);
CREATE TABLE dispute_accounting (
    id UUID PRIMARY KEY,
    dispute_id UUID NOT NULL REFERENCES dispute_case(id),
    type VARCHAR(20) NOT NULL CHECK (type IN ('CHARGEBACK','REVERSAL')),
    state VARCHAR(10) NOT NULL CHECK (state IN ('PENDING','POSTED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE(dispute_id,type)
);
ALTER TABLE journal_entry ADD COLUMN dispute_accounting_id UUID UNIQUE REFERENCES dispute_accounting(id);
ALTER TABLE journal_entry DROP CONSTRAINT journal_source;
ALTER TABLE journal_entry ADD CONSTRAINT journal_source CHECK (
    (command_id IS NOT NULL AND movement_id IS NULL AND dispute_accounting_id IS NULL AND payment_id IS NOT NULL)
    OR (command_id IS NULL AND movement_id IS NOT NULL AND dispute_accounting_id IS NULL)
    OR (command_id IS NULL AND movement_id IS NULL AND dispute_accounting_id IS NOT NULL AND payment_id IS NOT NULL)
);
CREATE OR REPLACE FUNCTION reject_closed_journal_posting() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM journal_entry e
        LEFT JOIN payment_command c ON c.id=e.command_id
        LEFT JOIN money_movement m ON m.id=e.movement_id
        LEFT JOIN dispute_accounting d ON d.id=e.dispute_accounting_id
        WHERE e.id=NEW.entry_id AND (c.state='PENDING' OR m.status='PENDING' OR d.state='PENDING')
    ) THEN
        RAISE EXCEPTION 'cannot append to a completed journal entry' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE FUNCTION active_disputed_minor(target UUID) RETURNS NUMERIC LANGUAGE sql STABLE AS $$
    SELECT COALESCE(SUM(amount_minor),0) FROM dispute_case WHERE payment_id=target AND status<>'WON'
$$;
CREATE FUNCTION merchant_dispute_debt(merchant TEXT, target_currency TEXT) RETURNS NUMERIC LANGUAGE sql STABLE AS $$
    SELECT COALESCE(SUM(CASE WHEN p.side='DEBIT' THEN p.amount_minor ELSE -p.amount_minor END),0)
    FROM journal_posting p JOIN journal_entry e ON e.id=p.entry_id
    WHERE p.account='MERCHANT_DISPUTE_RECEIVABLE:'||merchant AND e.currency=target_currency
$$;

CREATE FUNCTION enforce_dispute_terms() RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE
    capture payment%ROWTYPE;
    allocated NUMERIC;
BEGIN
    PERFORM pg_advisory_xact_lock(hashtextextended(NEW.merchant_id||':'||NEW.currency,1));
    SELECT * INTO capture FROM payment WHERE id=NEW.payment_id FOR UPDATE;
    IF NOT FOUND OR capture.merchant_id<>NEW.merchant_id OR capture.currency<>NEW.currency OR capture.status<>'CAPTURED' THEN
        RAISE EXCEPTION 'dispute must reference an owned captured payment' USING ERRCODE='23514';
    END IF;
    IF TG_OP='INSERT' AND NEW.status<>'OPEN' THEN
        RAISE EXCEPTION 'invalid initial dispute state' USING ERRCODE='23514';
    END IF;
    IF TG_OP='UPDATE' THEN
        IF (NEW.id,NEW.merchant_id,NEW.payment_id,NEW.provider_reference,NEW.currency,NEW.amount_minor,NEW.reason,
            NEW.deadline,NEW.charged_pending_minor,NEW.charged_available_minor,NEW.charged_debt_minor)
           IS DISTINCT FROM (OLD.id,OLD.merchant_id,OLD.payment_id,OLD.provider_reference,OLD.currency,OLD.amount_minor,OLD.reason,
            OLD.deadline,OLD.charged_pending_minor,OLD.charged_available_minor,OLD.charged_debt_minor) THEN
            RAISE EXCEPTION 'dispute terms are immutable' USING ERRCODE='23514';
        END IF;
        IF NEW.status<>OLD.status AND NOT (
            (OLD.status='OPEN' AND NEW.status IN ('EVIDENCE_SUBMITTED','LOST'))
            OR (OLD.status='EVIDENCE_SUBMITTED' AND NEW.status IN ('WON','LOST'))
        ) THEN
            RAISE EXCEPTION 'invalid dispute transition' USING ERRCODE='23514';
        END IF;
    END IF;
    IF NEW.status<>'WON' THEN
        SELECT COALESCE(SUM(amount_minor),0) INTO allocated FROM dispute_case
          WHERE payment_id=NEW.payment_id AND id<>NEW.id AND status<>'WON';
        allocated:=allocated+(SELECT COALESCE(SUM(amount_minor),0) FROM money_movement
          WHERE payment_id=NEW.payment_id AND type='REFUND' AND status IN ('PENDING','COMPLETED'));
        IF allocated+NEW.amount_minor>capture.captured_minor THEN
            RAISE EXCEPTION 'refunds and disputes exceed captured amount' USING ERRCODE='23514';
        END IF;
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER dispute_terms BEFORE INSERT OR UPDATE ON dispute_case
FOR EACH ROW EXECUTE FUNCTION enforce_dispute_terms();

CREATE FUNCTION validate_dispute_journal() RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE
    target UUID;
    operation dispute_accounting%ROWTYPE;
    dispute dispute_case%ROWTYPE;
    entry journal_entry%ROWTYPE;
    debit_total NUMERIC;
    credit_total NUMERIC;
BEGIN
    IF TG_TABLE_NAME='dispute_accounting' THEN target:=NEW.id;
    ELSE target:=NEW.dispute_accounting_id; END IF;
    IF target IS NULL THEN RETURN NULL; END IF;
    SELECT * INTO operation FROM dispute_accounting WHERE id=target;
    SELECT * INTO dispute FROM dispute_case WHERE id=operation.dispute_id;
    SELECT * INTO entry FROM journal_entry WHERE dispute_accounting_id=target;
    IF operation.state<>'POSTED' OR entry.id IS NULL OR entry.payment_id<>dispute.payment_id OR entry.currency<>dispute.currency THEN
        RAISE EXCEPTION 'dispute accounting has no matching posted journal' USING ERRCODE='23514';
    END IF;
    SELECT COALESCE(SUM(amount_minor) FILTER (WHERE side='DEBIT'),0),
        COALESCE(SUM(amount_minor) FILTER (WHERE side='CREDIT'),0)
      INTO debit_total,credit_total FROM journal_posting WHERE entry_id=entry.id;
    IF debit_total<>dispute.amount_minor OR credit_total<>dispute.amount_minor THEN
        RAISE EXCEPTION 'dispute accounting amount differs from journal' USING ERRCODE='23514';
    END IF;
    IF operation.type='REVERSAL' AND dispute.status<>'WON' THEN
        RAISE EXCEPTION 'only won disputes have reversals' USING ERRCODE='23514';
    END IF;
    RETURN NULL;
END;
$$;
CREATE CONSTRAINT TRIGGER dispute_accounting_integrity AFTER INSERT OR UPDATE ON dispute_accounting
DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION validate_dispute_journal();
CREATE CONSTRAINT TRIGGER dispute_journal_integrity AFTER INSERT ON journal_entry
DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION validate_dispute_journal();

CREATE FUNCTION require_dispute_accounting() RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE
    current_status TEXT;
BEGIN
    SELECT status INTO current_status FROM dispute_case WHERE id=NEW.id;
    IF NOT EXISTS(SELECT 1 FROM dispute_accounting WHERE dispute_id=NEW.id AND type='CHARGEBACK' AND state='POSTED') THEN
        RAISE EXCEPTION 'dispute is missing its chargeback journal' USING ERRCODE='23514';
    END IF;
    IF current_status='WON' AND NOT EXISTS(SELECT 1 FROM dispute_accounting WHERE dispute_id=NEW.id AND type='REVERSAL' AND state='POSTED') THEN
        RAISE EXCEPTION 'won dispute is missing its reversal journal' USING ERRCODE='23514';
    END IF;
    RETURN NULL;
END;
$$;
CREATE CONSTRAINT TRIGGER dispute_case_accounting AFTER INSERT OR UPDATE ON dispute_case
DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION require_dispute_accounting();

-- Preserve existing movement protections while including disputes in captured allocation.
CREATE OR REPLACE FUNCTION enforce_movement_terms() RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE
    capture payment%ROWTYPE;
    destination beneficiary%ROWTYPE;
    allocated NUMERIC;
    available NUMERIC;
    reserved NUMERIC;
BEGIN
    PERFORM pg_advisory_xact_lock(hashtextextended(NEW.merchant_id||':'||NEW.currency,1));
    IF TG_OP='INSERT' AND NOT (
        (NEW.type='PAYOUT' AND NEW.status='REQUESTED')
        OR (NEW.type IN ('REFUND','SETTLEMENT') AND NEW.status='PENDING')
    ) THEN
        RAISE EXCEPTION 'invalid initial movement state' USING ERRCODE='23514';
    END IF;
    IF TG_OP='UPDATE' THEN
        IF (NEW.id,NEW.merchant_id,NEW.idempotency_key,NEW.fingerprint,NEW.type,
            NEW.payment_id,NEW.beneficiary_id,NEW.currency,NEW.amount_minor,NEW.fee_minor,
            NEW.scenario,NEW.liability_account)
            IS DISTINCT FROM
           (OLD.id,OLD.merchant_id,OLD.idempotency_key,OLD.fingerprint,OLD.type,
            OLD.payment_id,OLD.beneficiary_id,OLD.currency,OLD.amount_minor,OLD.fee_minor,
            OLD.scenario,OLD.liability_account) THEN
            RAISE EXCEPTION 'movement terms are immutable' USING ERRCODE='23514';
        END IF;
        IF NEW.status<>OLD.status AND NOT (
            (OLD.status='REQUESTED' AND NEW.status IN ('APPROVED','REJECTED'))
            OR (OLD.status='APPROVED' AND NEW.status IN ('PENDING','REJECTED'))
            OR (OLD.status='PENDING' AND NEW.status IN ('COMPLETED','DECLINED'))
        ) THEN
            RAISE EXCEPTION 'invalid movement transition' USING ERRCODE='23514';
        END IF;
        IF OLD.initial_response IS NOT NULL AND NEW.initial_response IS DISTINCT FROM OLD.initial_response THEN
            RAISE EXCEPTION 'movement initial result is immutable' USING ERRCODE='23514';
        END IF;
    END IF;

    IF NEW.type='REFUND' THEN
        SELECT * INTO capture FROM payment WHERE id=NEW.payment_id FOR UPDATE;
        IF NOT FOUND OR capture.merchant_id<>NEW.merchant_id OR capture.currency<>NEW.currency OR capture.status<>'CAPTURED' THEN
            RAISE EXCEPTION 'refund does not reference an owned captured payment' USING ERRCODE='23514';
        END IF;
        IF NEW.liability_account NOT IN ('MERCHANT_PAYABLE:'||NEW.merchant_id,'MERCHANT_AVAILABLE:'||NEW.merchant_id) THEN
            RAISE EXCEPTION 'refund funding account is invalid' USING ERRCODE='23514';
        END IF;
        IF TG_OP='INSERT' AND NEW.liability_account<>(CASE
            WHEN EXISTS(SELECT 1 FROM settlement_item WHERE payment_id=NEW.payment_id)
            THEN 'MERCHANT_AVAILABLE:'||NEW.merchant_id ELSE 'MERCHANT_PAYABLE:'||NEW.merchant_id END) THEN
            RAISE EXCEPTION 'refund funding account differs from settlement state' USING ERRCODE='23514';
        END IF;
        IF NEW.status IN ('PENDING','COMPLETED') THEN
            SELECT COALESCE(SUM(amount_minor),0) INTO allocated
            FROM money_movement WHERE type='REFUND' AND payment_id=NEW.payment_id
                AND id<>NEW.id AND status IN ('PENDING','COMPLETED');
            IF allocated+active_disputed_minor(NEW.payment_id)+NEW.amount_minor>capture.captured_minor THEN
                RAISE EXCEPTION 'refund exceeds captured amount' USING ERRCODE='23514';
            END IF;
        END IF;
    ELSIF NEW.type='PAYOUT' THEN
        SELECT * INTO destination FROM beneficiary WHERE id=NEW.beneficiary_id;
        IF NOT FOUND OR destination.merchant_id<>NEW.merchant_id OR destination.currency<>NEW.currency THEN
            RAISE EXCEPTION 'payout does not reference an owned beneficiary' USING ERRCODE='23514';
        END IF;
        IF NEW.liability_account<>'MERCHANT_AVAILABLE:'||NEW.merchant_id THEN
            RAISE EXCEPTION 'payout funding account is invalid' USING ERRCODE='23514';
        END IF;
    END IF;

    IF NEW.liability_account='MERCHANT_AVAILABLE:'||NEW.merchant_id THEN
        SELECT COALESCE(SUM(CASE WHEN p.side='CREDIT' THEN p.amount_minor ELSE -p.amount_minor END),0)
          INTO available FROM journal_posting p JOIN journal_entry e ON e.id=p.entry_id
          WHERE p.account=NEW.liability_account AND e.currency=NEW.currency;
        SELECT COALESCE(SUM(amount_minor),0) INTO reserved FROM money_movement
          WHERE merchant_id=NEW.merchant_id AND currency=NEW.currency AND liability_account=NEW.liability_account
            AND id<>NEW.id AND status IN ('REQUESTED','APPROVED','PENDING');
        IF NEW.status IN ('REQUESTED','APPROVED','PENDING') THEN
            reserved := reserved+NEW.amount_minor;
        END IF;
        IF reserved>available OR (TG_OP='INSERT' AND
            reserved>GREATEST(0,available-merchant_dispute_debt(NEW.merchant_id,NEW.currency))) THEN
            RAISE EXCEPTION 'movement reservations exceed available funds' USING ERRCODE='23514';
        END IF;
    END IF;
    RETURN NEW;
END;
$$;

CREATE OR REPLACE FUNCTION enforce_settlement_item() RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE
    batch money_movement%ROWTYPE;
    capture payment%ROWTYPE;
    refunded NUMERIC;
BEGIN
    SELECT * INTO batch FROM money_movement WHERE id=NEW.settlement_id;
    SELECT * INTO capture FROM payment WHERE id=NEW.payment_id FOR UPDATE;
    IF batch.type IS DISTINCT FROM 'SETTLEMENT' OR batch.status IS DISTINCT FROM 'PENDING'
        OR capture.status IS DISTINCT FROM 'CAPTURED' OR capture.merchant_id IS DISTINCT FROM batch.merchant_id
        OR capture.currency IS DISTINCT FROM batch.currency THEN
        RAISE EXCEPTION 'settlement item does not match its batch' USING ERRCODE='23514';
    END IF;
    IF EXISTS(SELECT 1 FROM money_movement WHERE payment_id=NEW.payment_id AND type='REFUND' AND status='PENDING') THEN
        RAISE EXCEPTION 'payment has an unfinished refund' USING ERRCODE='23514';
    END IF;
    SELECT COALESCE(SUM(amount_minor),0) INTO refunded FROM money_movement
      WHERE payment_id=NEW.payment_id AND type='REFUND' AND status='COMPLETED';
    IF NEW.amount_minor<>capture.captured_minor-refunded-active_disputed_minor(NEW.payment_id) THEN
        RAISE EXCEPTION 'settlement item differs from net captured proceeds' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END;
$$;
