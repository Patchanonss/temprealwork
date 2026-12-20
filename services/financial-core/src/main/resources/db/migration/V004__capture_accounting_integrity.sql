-- A completed capture and its journal entry must agree across all financial records.
CREATE FUNCTION validate_capture_accounting() RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE
    target UUID;
    command_row payment_command%ROWTYPE;
    payment_row payment%ROWTYPE;
    entry_row journal_entry%ROWTYPE;
    debit_total NUMERIC;
    credit_total NUMERIC;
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

        IF entry_row.payment_id <> command_row.payment_id
            OR entry_row.currency <> payment_row.currency
            OR payment_row.merchant_id <> command_row.merchant_id
            OR payment_row.status <> 'CAPTURED'
            OR payment_row.captured_minor <> command_row.amount_minor
            OR debit_total <> command_row.amount_minor
            OR credit_total <> command_row.amount_minor THEN
            RAISE EXCEPTION 'capture % differs from its financial records', target USING ERRCODE = '23514';
        END IF;
    ELSIF entry_row.id IS NOT NULL THEN
        RAISE EXCEPTION 'journal entry belongs to a non-capture command %', target USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER command_capture_accounting
AFTER INSERT OR UPDATE ON payment_command DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW EXECUTE FUNCTION validate_capture_accounting();

CREATE CONSTRAINT TRIGGER journal_capture_accounting
AFTER INSERT ON journal_entry DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW EXECUTE FUNCTION validate_capture_accounting();
