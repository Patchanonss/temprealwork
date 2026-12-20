-- Preserve the business identity and funding source of a movement once reserved.
CREATE FUNCTION enforce_movement_terms() RETURNS TRIGGER LANGUAGE plpgsql AS $$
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
            IF allocated+NEW.amount_minor>capture.captured_minor THEN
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
        IF reserved>available THEN
            RAISE EXCEPTION 'movement reservations exceed available funds' USING ERRCODE='23514';
        END IF;
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER movement_terms BEFORE INSERT OR UPDATE OF
    status,id,merchant_id,idempotency_key,fingerprint,type,payment_id,beneficiary_id,
    currency,amount_minor,fee_minor,scenario,liability_account,initial_response
ON money_movement FOR EACH ROW EXECUTE FUNCTION enforce_movement_terms();

CREATE FUNCTION enforce_settlement_item() RETURNS TRIGGER LANGUAGE plpgsql AS $$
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
    IF NEW.amount_minor<>capture.captured_minor-refunded THEN
        RAISE EXCEPTION 'settlement item differs from net captured proceeds' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER settlement_item_terms BEFORE INSERT ON settlement_item
FOR EACH ROW EXECUTE FUNCTION enforce_settlement_item();
CREATE TRIGGER immutable_settlement_item BEFORE UPDATE OR DELETE ON settlement_item
FOR EACH ROW EXECUTE FUNCTION reject_ledger_mutation();
