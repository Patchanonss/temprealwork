CREATE TABLE risk_policy (
    merchant_id VARCHAR(100) NOT NULL,
    currency CHAR(3) NOT NULL,
    max_amount_minor BIGINT NOT NULL CHECK (max_amount_minor > 0),
    review_amount_minor BIGINT NOT NULL CHECK (review_amount_minor > 0 AND review_amount_minor <= max_amount_minor),
    velocity_limit INTEGER NOT NULL CHECK (velocity_limit > 0),
    window_seconds INTEGER NOT NULL CHECK (window_seconds > 0 AND window_seconds <= 86400),
    max_exposure_minor BIGINT CHECK (max_exposure_minor IS NULL OR max_exposure_minor > 0),
    revision INTEGER NOT NULL DEFAULT 1,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (merchant_id, currency)
);

CREATE TABLE risk_assessment (
    id UUID PRIMARY KEY,
    payment_id UUID NOT NULL UNIQUE,
    merchant_id VARCHAR(100) NOT NULL,
    currency CHAR(3) NOT NULL,
    amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
    country CHAR(2),
    merchant_tier VARCHAR(20) NOT NULL DEFAULT 'STANDARD',
    policy_revision INTEGER,
    observed_velocity BIGINT NOT NULL CHECK (observed_velocity >= 0),
    observed_exposure_minor BIGINT NOT NULL DEFAULT 0 CHECK (observed_exposure_minor >= 0),
    status VARCHAR(20) NOT NULL CHECK (status IN ('ALLOW','REVIEW','BLOCK','APPROVED','REJECTED')),
    reason VARCHAR(100) NOT NULL,
    review_reason VARCHAR(500),
    assigned_to VARCHAR(120),
    escalation_level VARCHAR(20) NOT NULL DEFAULT 'NORMAL' CHECK (escalation_level IN ('NORMAL','ELEVATED','CRITICAL')),
    escalation_notes VARCHAR(1000),
    explanation JSONB NOT NULL DEFAULT '{}'::jsonb,
    assessed_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    reviewed_at TIMESTAMPTZ
);
CREATE INDEX risk_velocity_idx ON risk_assessment(merchant_id, currency, assessed_at);
CREATE INDEX risk_review_queue_idx ON risk_assessment(merchant_id, assessed_at) WHERE status = 'REVIEW';
CREATE INDEX risk_assignee_idx ON risk_assessment(assigned_to, status) WHERE assigned_to IS NOT NULL;

CREATE TABLE risk_review_event (
    id UUID PRIMARY KEY,
    assessment_id UUID NOT NULL REFERENCES risk_assessment(id),
    status VARCHAR(20) NOT NULL,
    event_action VARCHAR(30) NOT NULL DEFAULT 'EVALUATED',
    actor_id VARCHAR(120) NOT NULL DEFAULT 'risk-engine',
    reason VARCHAR(500) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX risk_review_event_idx ON risk_review_event(assessment_id, created_at, id);
