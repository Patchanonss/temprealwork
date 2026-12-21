CREATE TABLE risk_policy (
    merchant_id VARCHAR(100) NOT NULL REFERENCES merchant_profile(merchant_id),
    currency CHAR(3) NOT NULL,
    max_amount_minor BIGINT NOT NULL CHECK (max_amount_minor>0),
    review_amount_minor BIGINT NOT NULL CHECK (review_amount_minor>0 AND review_amount_minor<=max_amount_minor),
    velocity_limit INTEGER NOT NULL CHECK (velocity_limit>0),
    window_seconds INTEGER NOT NULL CHECK (window_seconds>0),
    revision INTEGER NOT NULL DEFAULT 1,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY(merchant_id,currency)
);
CREATE TABLE risk_assessment (
    id UUID PRIMARY KEY,
    payment_id UUID NOT NULL UNIQUE REFERENCES payment(id),
    merchant_id VARCHAR(100) NOT NULL,
    currency CHAR(3) NOT NULL,
    amount_minor BIGINT NOT NULL CHECK (amount_minor>0),
    policy_revision INTEGER,
    observed_velocity BIGINT NOT NULL CHECK (observed_velocity>=0),
    status VARCHAR(20) NOT NULL CHECK (status IN ('ALLOW','REVIEW','BLOCK','APPROVED','REJECTED')),
    reason VARCHAR(100) NOT NULL,
    review_reason VARCHAR(500),
    assessed_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    reviewed_at TIMESTAMPTZ
);
CREATE INDEX risk_velocity_idx ON risk_assessment(merchant_id,currency,assessed_at);
CREATE INDEX risk_review_queue_idx ON risk_assessment(merchant_id,assessed_at) WHERE status='REVIEW';
CREATE TABLE risk_review_event (
    id UUID PRIMARY KEY,
    assessment_id UUID NOT NULL REFERENCES risk_assessment(id),
    status VARCHAR(20) NOT NULL,
    reason VARCHAR(500) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
