CREATE TABLE merchant_provider_route (
    merchant_id VARCHAR(100) NOT NULL REFERENCES merchant_profile(merchant_id),
    currency CHAR(3) NOT NULL,
    provider VARCHAR(30) NOT NULL CHECK(provider IN ('CARD_SIMULATOR','BANK_SIMULATOR')),
    revision INTEGER NOT NULL DEFAULT 1 CHECK(revision>0),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY(merchant_id,currency)
);
CREATE TABLE payment_provider_assignment (
    payment_id UUID PRIMARY KEY REFERENCES payment(id),
    provider VARCHAR(30) NOT NULL CHECK(provider IN ('CARD_SIMULATOR','BANK_SIMULATOR')),
    route_revision INTEGER,
    assigned_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
-- Earlier payment and refund commands were executed through the original card simulator.
INSERT INTO payment_provider_assignment(payment_id,provider)
SELECT id,'CARD_SIMULATOR' FROM payment ON CONFLICT DO NOTHING;
CREATE TRIGGER immutable_payment_provider BEFORE UPDATE OR DELETE ON payment_provider_assignment
FOR EACH ROW EXECUTE FUNCTION reject_ledger_mutation();
