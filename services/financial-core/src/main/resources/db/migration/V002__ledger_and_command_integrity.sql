ALTER TABLE payment_command ADD CONSTRAINT command_completion_consistency CHECK (
    (state = 'PENDING' AND result IS NULL AND completed_at IS NULL AND provider_outcome IS NULL) OR
    (state = 'COMPLETED' AND result IS NOT NULL AND completed_at IS NOT NULL
        AND provider_outcome IS NOT NULL AND provider_outcome IN ('APPROVED','DECLINED'))
);
ALTER TABLE payment_command ADD CONSTRAINT command_operation_valid CHECK (
    (operation IN ('CREATE','AUTHORIZE','CAPTURE') AND amount_minor > 0) OR
    (operation = 'CANCEL' AND amount_minor = 0)
);
ALTER TABLE payment ADD CONSTRAINT payment_amount_state_consistency CHECK (
    (status IN ('CREATED','DECLINED') AND authorized_minor = 0 AND captured_minor = 0) OR
    (status = 'AUTHORIZED' AND authorized_minor = amount_minor AND captured_minor = 0) OR
    (status = 'CAPTURED' AND authorized_minor = amount_minor AND captured_minor > 0) OR
    (status = 'CANCELED' AND captured_minor = 0)
);

CREATE FUNCTION validate_journal_balance() RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE
    target UUID;
    debit_total NUMERIC;
    credit_total NUMERIC;
BEGIN
    IF TG_TABLE_NAME = 'journal_entry' THEN
        target := NEW.id;
    ELSE
        target := NEW.entry_id;
    END IF;
    SELECT COALESCE(SUM(amount_minor) FILTER (WHERE side = 'DEBIT'), 0),
           COALESCE(SUM(amount_minor) FILTER (WHERE side = 'CREDIT'), 0)
      INTO debit_total, credit_total
      FROM journal_posting WHERE entry_id = target;
    IF debit_total = 0 OR debit_total <> credit_total THEN
        RAISE EXCEPTION 'journal entry % is unbalanced', target USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER journal_entry_balance
AFTER INSERT ON journal_entry DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW EXECUTE FUNCTION validate_journal_balance();

CREATE CONSTRAINT TRIGGER journal_posting_balance
AFTER INSERT ON journal_posting DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW EXECUTE FUNCTION validate_journal_balance();

CREATE FUNCTION reject_ledger_mutation() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'posted ledger records are immutable' USING ERRCODE = '23514';
END;
$$;

CREATE TRIGGER immutable_journal_entries BEFORE UPDATE OR DELETE ON journal_entry
FOR EACH ROW EXECUTE FUNCTION reject_ledger_mutation();

CREATE TRIGGER immutable_journal_postings BEFORE UPDATE OR DELETE ON journal_posting
FOR EACH ROW EXECUTE FUNCTION reject_ledger_mutation();

-- Validate records created by the initial release before installing the migration.
DO $$
BEGIN
    IF EXISTS (
        SELECT e.id FROM journal_entry e LEFT JOIN journal_posting p ON p.entry_id=e.id
        GROUP BY e.id
        HAVING COALESCE(SUM(p.amount_minor) FILTER (WHERE p.side='DEBIT'), 0) = 0
        OR COALESCE(SUM(p.amount_minor) FILTER (WHERE p.side='DEBIT'), 0)
           <> COALESCE(SUM(p.amount_minor) FILTER (WHERE p.side='CREDIT'), 0)
    ) THEN
        RAISE EXCEPTION 'existing journal contains an unbalanced entry';
    END IF;
END;
$$;

CREATE FUNCTION reject_closed_journal_posting() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM journal_entry e
        JOIN payment_command c ON c.id = e.command_id
        WHERE e.id = NEW.entry_id AND c.state = 'PENDING'
    ) THEN
        RAISE EXCEPTION 'cannot append to a completed journal entry' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER journal_posting_open_command BEFORE INSERT ON journal_posting
FOR EACH ROW EXECUTE FUNCTION reject_closed_journal_posting();
