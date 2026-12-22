CREATE TABLE merchant_profile (
    merchant_id VARCHAR(100) PRIMARY KEY,
    legal_name VARCHAR(200) NOT NULL,
    country CHAR(2) NOT NULL,
    status VARCHAR(20) NOT NULL CHECK (status IN ('DRAFT','SUBMITTED','ACTIVE','REJECTED','SUSPENDED')),
    risk_tier VARCHAR(20) NOT NULL DEFAULT 'STANDARD' CHECK (risk_tier IN ('STANDARD','GROWTH','ENTERPRISE','HIGH_RISK')),
    tax_id VARCHAR(80),
    kyc_enforcement_override BOOLEAN,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE merchant_review (
    id UUID PRIMARY KEY,
    merchant_id VARCHAR(100) NOT NULL REFERENCES merchant_profile(merchant_id),
    action VARCHAR(30) NOT NULL,
    previous_status VARCHAR(20),
    next_status VARCHAR(20) NOT NULL,
    reason VARCHAR(500),
    actor_id VARCHAR(120) NOT NULL DEFAULT 'system',
    actor_role VARCHAR(40) NOT NULL DEFAULT 'OPS_ADMIN',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX merchant_review_history_idx ON merchant_review(merchant_id, created_at, id);

CREATE TABLE merchant_api_key (
    id UUID PRIMARY KEY,
    merchant_id VARCHAR(100) NOT NULL REFERENCES merchant_profile(merchant_id),
    name VARCHAR(100) NOT NULL,
    token_hash CHAR(64) NOT NULL UNIQUE,
    role VARCHAR(20) NOT NULL CHECK (role IN ('ADMIN','PAYMENTS','READ_ONLY')),
    scopes TEXT[] NOT NULL DEFAULT ARRAY['payments:read','payments:write'],
    grace_expires_at TIMESTAMPTZ,
    replaced_by_id UUID REFERENCES merchant_api_key(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    revoked_at TIMESTAMPTZ
);
CREATE INDEX merchant_api_key_owner_idx ON merchant_api_key(merchant_id, created_at);
CREATE INDEX merchant_api_key_active_idx ON merchant_api_key(merchant_id, token_hash) WHERE revoked_at IS NULL;
