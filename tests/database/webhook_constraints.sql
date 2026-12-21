-- Verify queue identities, lease invariants and immutable provider assignments.
BEGIN;
DO $$
DECLARE
    merchant TEXT := 'db-webhook-'||gen_random_uuid()::text;
    fixture_payment UUID := gen_random_uuid();
    subscription_id UUID := gen_random_uuid();
    event_id UUID := gen_random_uuid();
    delivery_id UUID := gen_random_uuid();
    rejected BOOLEAN := FALSE;
BEGIN
    INSERT INTO merchant_profile(merchant_id,legal_name,country,status)
        VALUES(merchant,'Webhook fixture','US','ACTIVE');
    INSERT INTO payment(id,merchant_id,amount_minor,currency,scenario,status)
        VALUES(fixture_payment,merchant,100,'USD','APPROVE','CREATED');
    INSERT INTO payment_provider_assignment(payment_id,provider) VALUES(fixture_payment,'CARD_SIMULATOR');
    BEGIN
        UPDATE payment_provider_assignment SET provider='BANK_SIMULATOR' WHERE payment_provider_assignment.payment_id=fixture_payment;
    EXCEPTION WHEN check_violation THEN rejected:=TRUE;
    END;
    IF NOT rejected THEN RAISE EXCEPTION 'provider assignment was mutable'; END IF;
    rejected:=FALSE;

    INSERT INTO webhook_subscription(id,merchant_id,name,target_url,signing_secret,event_types)
        VALUES(subscription_id,merchant,'fixture','http://127.0.0.1:8084/simulator/webhooks/fixture/success','simulation',ARRAY['payment.created']);
    INSERT INTO notification_event(id,source,merchant_id,event_type,payload,occurred_at)
        VALUES(event_id,'PAYMENT',merchant,'payment.created','{}',now());
    INSERT INTO webhook_delivery(id,event_id,subscription_id,status)
        VALUES(delivery_id,event_id,subscription_id,'QUEUED');
    BEGIN
        INSERT INTO webhook_delivery(id,event_id,subscription_id,status)
            VALUES(gen_random_uuid(),event_id,subscription_id,'QUEUED');
    EXCEPTION WHEN unique_violation THEN rejected:=TRUE;
    END;
    IF NOT rejected THEN RAISE EXCEPTION 'duplicate event delivery was accepted'; END IF;
    rejected:=FALSE;
    BEGIN
        UPDATE webhook_delivery SET status='IN_FLIGHT' WHERE id=delivery_id;
    EXCEPTION WHEN check_violation THEN rejected:=TRUE;
    END;
    IF NOT rejected THEN RAISE EXCEPTION 'in-flight delivery without lease was accepted'; END IF;
END;
$$;
ROLLBACK;
