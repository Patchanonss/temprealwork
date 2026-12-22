CREATE TABLE kyc_country_rule (
    country CHAR(2) PRIMARY KEY,
    required_documents TEXT[] NOT NULL,
    require_tax_id BOOLEAN NOT NULL DEFAULT FALSE,
    max_document_age_days INTEGER NOT NULL DEFAULT 365 CHECK (max_document_age_days > 0),
    enforce_on_approve BOOLEAN NOT NULL DEFAULT FALSE,
    notes VARCHAR(500),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

INSERT INTO kyc_country_rule(country, required_documents, require_tax_id, max_document_age_days, enforce_on_approve, notes) VALUES
    ('US', ARRAY['CERTIFICATE_OF_INCORPORATION','EIN_LETTER','DIRECTOR_ID'], TRUE, 365, FALSE, 'Standard US KYB checklist'),
    ('GB', ARRAY['COMPANIES_HOUSE_CERT','DIRECTOR_ID','PROOF_OF_ADDRESS'], FALSE, 365, FALSE, 'UK Companies House checklist'),
    ('DE', ARRAY['COMMERCIAL_REGISTER_EXTRACT','BENEFICIAL_OWNER_DECLARATION','DIRECTOR_ID'], TRUE, 180, FALSE, 'German Handelsregister checklist'),
    ('TH', ARRAY['DBD_REGISTRATION','TAX_REGISTRATION','AUTHORIZED_SIGNATORY_ID'], TRUE, 180, FALSE, 'Thailand DBD checklist'),
    ('SG', ARRAY['ACRA_BIZFILE','DIRECTOR_ID','BANK_STATEMENT'], TRUE, 180, FALSE, 'Singapore ACRA checklist'),
    ('JP', ARRAY['REGISTRY_CERTIFICATE','SEAL_CERTIFICATE','REPRESENTATIVE_ID'], TRUE, 180, FALSE, 'Japan corporate registry checklist'),
    ('CY', ARRAY['CERTIFICATE_OF_INCORPORATION','DIRECTOR_ID','UBO_DECLARATION','SOURCE_OF_FUNDS'], TRUE, 180, TRUE, 'Enhanced due diligence jurisdiction')
ON CONFLICT (country) DO NOTHING;

CREATE TABLE kyc_document (
    id UUID PRIMARY KEY,
    merchant_id VARCHAR(100) NOT NULL REFERENCES merchant_profile(merchant_id),
    document_type VARCHAR(60) NOT NULL,
    reference_number VARCHAR(120) NOT NULL,
    issuing_country CHAR(2) NOT NULL,
    storage_uri VARCHAR(500) NOT NULL,
    issued_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ,
    status VARCHAR(20) NOT NULL CHECK (status IN ('SUBMITTED','VERIFIED','REJECTED','EXPIRED')),
    reviewer_id VARCHAR(120),
    review_reason VARCHAR(500),
    submitted_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    reviewed_at TIMESTAMPTZ,
    CHECK (expires_at IS NULL OR expires_at > issued_at)
);
CREATE INDEX kyc_document_merchant_idx ON kyc_document(merchant_id, document_type, submitted_at DESC);
CREATE INDEX kyc_document_status_idx ON kyc_document(status, submitted_at);

CREATE TABLE merchant_outbox (
    id UUID PRIMARY KEY,
    merchant_id VARCHAR(100) NOT NULL,
    event_type VARCHAR(80) NOT NULL,
    aggregate_type VARCHAR(40) NOT NULL,
    aggregate_id VARCHAR(120) NOT NULL,
    correlation_id VARCHAR(100) NOT NULL,
    actor_id VARCHAR(120),
    actor_role VARCHAR(40),
    payload JSONB NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_at TIMESTAMPTZ,
    dead_at TIMESTAMPTZ,
    attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_error VARCHAR(500)
);
CREATE INDEX merchant_outbox_due_idx ON merchant_outbox(next_attempt_at, occurred_at)
    WHERE published_at IS NULL AND dead_at IS NULL;
CREATE INDEX merchant_outbox_merchant_idx ON merchant_outbox(merchant_id, occurred_at);
