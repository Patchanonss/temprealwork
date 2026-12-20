CREATE TABLE merchant_profile (
    merchant_id VARCHAR(100) PRIMARY KEY,
    legal_name VARCHAR(200) NOT NULL,
    country CHAR(2) NOT NULL,
    status VARCHAR(20) NOT NULL CHECK (status IN ('DRAFT','SUBMITTED','ACTIVE','REJECTED','SUSPENDED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE merchant_review (
    id UUID PRIMARY KEY,
    merchant_id VARCHAR(100) NOT NULL REFERENCES merchant_profile(merchant_id),
    action VARCHAR(20) NOT NULL,
    previous_status VARCHAR(20),
    next_status VARCHAR(20) NOT NULL,
    reason VARCHAR(500),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX merchant_review_history_idx ON merchant_review(merchant_id, created_at, id);
CREATE TABLE merchant_api_key (
    id UUID PRIMARY KEY,
    merchant_id VARCHAR(100) NOT NULL REFERENCES merchant_profile(merchant_id),
    name VARCHAR(100) NOT NULL,
    token_hash CHAR(64) NOT NULL UNIQUE,
    role VARCHAR(20) NOT NULL CHECK (role IN ('ADMIN','PAYMENTS','READ_ONLY')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    revoked_at TIMESTAMPTZ
);
CREATE INDEX merchant_api_key_owner_idx ON merchant_api_key(merchant_id, created_at);
