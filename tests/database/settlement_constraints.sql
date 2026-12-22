-- Verify settlement-operations double-entry balance, immutability, 4-eyes checks, and fee delta column.
BEGIN;
DO $$
DECLARE
    m TEXT := 'db-settle-' || gen_random_uuid()::text;
    j UUID := gen_random_uuid();
    rejected BOOLEAN := FALSE;
    delta BIGINT;
BEGIN
    -- 1. Unbalanced journal entry must be rejected at deferred constraint check.
    BEGIN
        INSERT INTO settlement_journal_entry(id, merchant_id, reference_type, reference_id, currency)
            VALUES (j, m, 'ADJUSTMENT', 'unbal', 'USD');
        INSERT INTO settlement_journal_posting(entry_id, line_number, account, side, amount_minor)
            VALUES (j, 1, 'CASH_AT_BANK', 'DEBIT', 500),
                   (j, 2, 'MERCHANT_AVAILABLE:' || m, 'CREDIT', 499);
        SET CONSTRAINTS ALL IMMEDIATE;
    EXCEPTION WHEN check_violation THEN
        rejected := TRUE;
    END;
    IF NOT rejected THEN RAISE EXCEPTION 'unbalanced settlement journal was accepted'; END IF;
    rejected := FALSE;

    -- 2. Balanced journal entry succeeds and rejects mutation.
    j := gen_random_uuid();
    INSERT INTO settlement_journal_entry(id, merchant_id, reference_type, reference_id, currency)
        VALUES (j, m, 'ADJUSTMENT', 'bal', 'USD');
    INSERT INTO settlement_journal_posting(entry_id, line_number, account, side, amount_minor)
        VALUES (j, 1, 'CASH_AT_BANK', 'DEBIT', 500),
               (j, 2, 'MERCHANT_AVAILABLE:' || m, 'CREDIT', 500);
    SET CONSTRAINTS ALL IMMEDIATE;

    BEGIN
        UPDATE settlement_journal_posting SET amount_minor = 501 WHERE entry_id = j AND line_number = 1;
    EXCEPTION WHEN check_violation THEN
        rejected := TRUE;
    END;
    IF NOT rejected THEN RAISE EXCEPTION 'settlement journal posting was mutable'; END IF;
    rejected := FALSE;

    -- 3. Self-approval on 4-eyes adjustment_journal must fail.
    BEGIN
        INSERT INTO adjustment_journal(id, merchant_id, currency, debit_account, credit_account,
            amount_minor, reason, status, requested_by, decided_by, decided_at)
        VALUES (gen_random_uuid(), m, 'USD', 'CASH_AT_BANK', 'MERCHANT_AVAILABLE:' || m,
            100, 'test', 'APPROVED', 'alice@meridian.test', 'alice@meridian.test', now());
    EXCEPTION WHEN check_violation THEN
        rejected := TRUE;
    END;
    IF NOT rejected THEN RAISE EXCEPTION 'adjustment self-approval was accepted'; END IF;
    rejected := FALSE;

    -- 4. Generated fee_delta_minor computes actual - expected.
    INSERT INTO recon_exception_detail(id, merchant_id, run_reference, payment_reference, exception_type,
        currency, expected_amount_minor, actual_amount_minor, expected_fee_minor, actual_fee_minor, status)
    VALUES (gen_random_uuid(), m, 'run-1', 'pay-1', 'FEE_MISMATCH', 'USD', 1000, 1000, 200, 275, 'OPEN')
    RETURNING fee_delta_minor INTO delta;
    IF delta <> 75 THEN RAISE EXCEPTION 'unexpected fee_delta_minor: %', delta; END IF;
END;
$$;
ROLLBACK;
