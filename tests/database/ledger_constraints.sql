-- Run against a development database after the financial-core migrations.
-- All fixtures are scoped to this transaction.
BEGIN;

DO $$
DECLARE
    payment_id UUID := gen_random_uuid();
    command_id UUID := gen_random_uuid();
    rejected BOOLEAN := FALSE;
BEGIN
    BEGIN
        INSERT INTO payment(id, merchant_id, amount_minor, currency, scenario, status, authorized_minor, captured_minor)
        VALUES (payment_id, 'db-integrity-test', 100, 'USD', 'APPROVE', 'CAPTURED', 100, 100);

        INSERT INTO payment_command(id, merchant_id, idempotency_key, payment_id, operation, fingerprint,
            amount_minor, state, result, provider_outcome, completed_at)
        VALUES (command_id, 'db-integrity-test', command_id::text, payment_id, 'CAPTURE', 'test',
            100, 'COMPLETED', '{}'::jsonb, 'APPROVED', now());

        SET CONSTRAINTS ALL IMMEDIATE;
    EXCEPTION WHEN check_violation THEN
        IF SQLERRM LIKE 'approved capture % has no journal entry' THEN
            rejected := TRUE;
        ELSE
            RAISE;
        END IF;
    END;
    IF NOT rejected THEN
        RAISE EXCEPTION 'approved capture without journal was accepted';
    END IF;
END;
$$;

DO $$
DECLARE
    payment_id UUID := gen_random_uuid();
    command_id UUID := gen_random_uuid();
    journal_id UUID := gen_random_uuid();
    rejected BOOLEAN := FALSE;
BEGIN
    BEGIN
        INSERT INTO payment(id, merchant_id, amount_minor, currency, scenario, status, authorized_minor, captured_minor)
        VALUES (payment_id, 'db-integrity-test', 100, 'USD', 'APPROVE', 'CAPTURED', 100, 100);

        INSERT INTO payment_command(id, merchant_id, idempotency_key, payment_id, operation, fingerprint, amount_minor, state)
        VALUES (command_id, 'db-integrity-test', command_id::text, payment_id, 'CAPTURE', 'test', 100, 'PENDING');

        INSERT INTO journal_entry(id, payment_id, command_id, currency)
        VALUES (journal_id, payment_id, command_id, 'USD');

        INSERT INTO journal_posting(entry_id, line_number, account, side, amount_minor)
        VALUES (journal_id, 1, 'PROCESSOR_RECEIVABLE', 'DEBIT', 100),
               (journal_id, 2, 'MERCHANT_PAYABLE:db-integrity-test', 'CREDIT', 90);

        UPDATE payment_command SET state = 'COMPLETED', result = '{}'::jsonb,
            provider_outcome = 'APPROVED', completed_at = now() WHERE id = command_id;
        SET CONSTRAINTS ALL IMMEDIATE;
    EXCEPTION WHEN check_violation THEN
        rejected := TRUE;
    END;
    IF NOT rejected THEN
        RAISE EXCEPTION 'unbalanced journal was accepted';
    END IF;
END;
$$;

ROLLBACK;
