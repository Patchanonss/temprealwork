-- Verify direct SQL cannot allocate a chargeback beyond capture or commit it without a journal.
BEGIN;
DO $$
DECLARE
    merchant TEXT := 'db-dispute-'||gen_random_uuid()::text;
    capture UUID := gen_random_uuid();
    command UUID := gen_random_uuid();
    journal UUID := gen_random_uuid();
    dispute UUID := gen_random_uuid();
    rejected BOOLEAN := FALSE;
BEGIN
    INSERT INTO merchant_profile(merchant_id,legal_name,country,status)
      VALUES (merchant,'Dispute integrity fixture','US','ACTIVE');
    INSERT INTO payment(id,merchant_id,amount_minor,currency,scenario,status,authorized_minor,captured_minor)
      VALUES (capture,merchant,100,'USD','APPROVE','CAPTURED',100,100);
    INSERT INTO payment_command(id,merchant_id,idempotency_key,payment_id,operation,fingerprint,amount_minor,state)
      VALUES (command,merchant,'capture',capture,'CAPTURE','test',100,'PENDING');
    INSERT INTO journal_entry(id,payment_id,command_id,currency) VALUES (journal,capture,command,'USD');
    INSERT INTO journal_posting(entry_id,line_number,account,side,amount_minor)
      VALUES (journal,1,'PROCESSOR_RECEIVABLE','DEBIT',100),(journal,2,'MERCHANT_PAYABLE:'||merchant,'CREDIT',100);
    UPDATE payment_command SET state='COMPLETED',result='{}',provider_outcome='APPROVED',completed_at=now() WHERE id=command;

    BEGIN
        INSERT INTO dispute_case(id,merchant_id,payment_id,provider_reference,currency,amount_minor,reason,deadline,status,
            charged_pending_minor,charged_available_minor,charged_debt_minor)
        VALUES (dispute,merchant,capture,'excess','USD',101,'test',now()+INTERVAL '1 day','OPEN',101,0,0);
    EXCEPTION WHEN check_violation THEN
        IF SQLERRM LIKE 'refunds and disputes exceed captured amount' THEN rejected:=TRUE; ELSE RAISE; END IF;
    END;
    IF NOT rejected THEN RAISE EXCEPTION 'excessive dispute was accepted'; END IF;
    rejected:=FALSE;

    BEGIN
        INSERT INTO dispute_case(id,merchant_id,payment_id,provider_reference,currency,amount_minor,reason,deadline,status,
            charged_pending_minor,charged_available_minor,charged_debt_minor)
        VALUES (dispute,merchant,capture,'missing-journal','USD',50,'test',now()+INTERVAL '1 day','OPEN',50,0,0);
        SET CONSTRAINTS ALL IMMEDIATE;
    EXCEPTION WHEN check_violation THEN
        IF SQLERRM LIKE 'dispute is missing its chargeback journal' THEN rejected:=TRUE; ELSE RAISE; END IF;
    END;
    IF NOT rejected THEN RAISE EXCEPTION 'dispute without journal was accepted'; END IF;
END;
$$;
ROLLBACK;
