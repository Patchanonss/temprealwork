-- Direct database regression scenarios. All fixtures are rolled back.
BEGIN;

DO $$
DECLARE
    merchant TEXT := 'db-movement-'||gen_random_uuid()::text;
    capture_id UUID := gen_random_uuid();
    command_id UUID := gen_random_uuid();
    journal_id UUID := gen_random_uuid();
    movement_id UUID := gen_random_uuid();
    destination_id UUID := gen_random_uuid();
    rejected BOOLEAN := FALSE;
BEGIN
    INSERT INTO merchant_profile(merchant_id,legal_name,country,status)
    VALUES (merchant,'Database Test','US','ACTIVE');
    INSERT INTO payment(id,merchant_id,amount_minor,currency,scenario,status,authorized_minor,captured_minor)
    VALUES (capture_id,merchant,100,'USD','APPROVE','CAPTURED',100,100);
    INSERT INTO payment_command(id,merchant_id,idempotency_key,payment_id,operation,fingerprint,amount_minor,state)
    VALUES (command_id,merchant,'capture',capture_id,'CAPTURE','test',100,'PENDING');
    INSERT INTO journal_entry(id,payment_id,command_id,currency) VALUES (journal_id,capture_id,command_id,'USD');
    INSERT INTO journal_posting(entry_id,line_number,account,side,amount_minor)
    VALUES (journal_id,1,'PROCESSOR_RECEIVABLE','DEBIT',100),
           (journal_id,2,'MERCHANT_PAYABLE:'||merchant,'CREDIT',100);
    UPDATE payment_command SET state='COMPLETED',result='{}',provider_outcome='APPROVED',completed_at=now()
      WHERE id=command_id;

    BEGIN
        INSERT INTO money_movement(id,merchant_id,idempotency_key,fingerprint,type,status,payment_id,currency,amount_minor,scenario,liability_account)
        VALUES (movement_id,merchant,'over-refund','test','REFUND','PENDING',capture_id,'USD',101,'APPROVE','MERCHANT_PAYABLE:'||merchant);
    EXCEPTION WHEN check_violation THEN
        IF SQLERRM LIKE 'refund exceeds captured amount' THEN rejected:=TRUE; ELSE RAISE; END IF;
    END;
    IF NOT rejected THEN RAISE EXCEPTION 'excessive refund was accepted'; END IF;
    rejected:=FALSE;

    INSERT INTO beneficiary(id,merchant_id,idempotency_key,name,bank_reference,currency)
    VALUES (destination_id,merchant,'beneficiary','Test destination','simulated','USD');

    BEGIN
        INSERT INTO money_movement(id,merchant_id,idempotency_key,fingerprint,type,status,beneficiary_id,currency,amount_minor,scenario,liability_account)
        VALUES (movement_id,merchant,'early-payout','test','PAYOUT','REQUESTED',destination_id,'USD',1,'APPROVE','MERCHANT_AVAILABLE:'||merchant);
    EXCEPTION WHEN check_violation THEN
        IF SQLERRM LIKE 'movement reservations exceed available funds' THEN rejected:=TRUE; ELSE RAISE; END IF;
    END;
    IF NOT rejected THEN RAISE EXCEPTION 'payout before settlement was accepted'; END IF;
    rejected:=FALSE;

    BEGIN
        INSERT INTO money_movement(id,merchant_id,idempotency_key,fingerprint,type,status,payment_id,currency,amount_minor,scenario,liability_account)
        VALUES (movement_id,merchant,'wrong-source','test','REFUND','PENDING',capture_id,'USD',1,'APPROVE','MERCHANT_AVAILABLE:'||merchant);
    EXCEPTION WHEN check_violation THEN
        IF SQLERRM LIKE 'refund funding account differs from settlement state' THEN rejected:=TRUE; ELSE RAISE; END IF;
    END;
    IF NOT rejected THEN RAISE EXCEPTION 'incorrect refund funding source was accepted'; END IF;

    SET CONSTRAINTS ALL IMMEDIATE;
END;
$$;

ROLLBACK;
