CREATE TABLE operator_account (
    id UUID PRIMARY KEY,
    email VARCHAR(254) NOT NULL UNIQUE,
    display_name VARCHAR(120) NOT NULL,
    role VARCHAR(30) NOT NULL CHECK (role IN ('OPS_ADMIN','OPS_RISK','OPS_FINANCE','OPS_SUPPORT','OPS_READ_ONLY')),
    password_hash VARCHAR(200) NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE operator_session (
    id UUID PRIMARY KEY,
    operator_id UUID NOT NULL REFERENCES operator_account(id),
    token_hash CHAR(64) NOT NULL UNIQUE,
    expires_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX operator_session_open_idx ON operator_session(operator_id) WHERE revoked_at IS NULL;

CREATE TABLE operator_audit (
    id UUID PRIMARY KEY,
    operator_id UUID NOT NULL REFERENCES operator_account(id),
    action VARCHAR(40) NOT NULL,
    previous_role VARCHAR(30),
    next_role VARCHAR(30),
    actor_id VARCHAR(120) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX operator_audit_idx ON operator_audit(operator_id, created_at, id);

CREATE TABLE approval_request (
    id UUID PRIMARY KEY,
    merchant_id VARCHAR(100) REFERENCES merchant_profile(merchant_id),
    action_type VARCHAR(40) NOT NULL CHECK (action_type IN (
        'MERCHANT_APPROVE','MERCHANT_SUSPEND','MERCHANT_RESUME',
        'MERCHANT_TIER_CHANGE','API_KEY_ADMIN_ISSUE','KYC_OVERRIDE'
    )),
    resource_type VARCHAR(40) NOT NULL,
    resource_id VARCHAR(120) NOT NULL,
    payload JSONB NOT NULL DEFAULT '{}'::jsonb,
    status VARCHAR(20) NOT NULL CHECK (status IN ('PENDING','APPROVED','REJECTED','CANCELED')),
    requested_by VARCHAR(120) NOT NULL,
    requested_role VARCHAR(40) NOT NULL,
    reason VARCHAR(500) NOT NULL,
    decided_by VARCHAR(120),
    decided_role VARCHAR(40),
    decision_reason VARCHAR(500),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    decided_at TIMESTAMPTZ,
    CHECK (decided_by IS NULL OR decided_by <> requested_by),
    CHECK ((status = 'PENDING' AND decided_at IS NULL AND decided_by IS NULL)
        OR (status <> 'PENDING' AND decided_at IS NOT NULL))
);
CREATE INDEX approval_request_status_idx ON approval_request(status, created_at);
CREATE INDEX approval_request_merchant_idx ON approval_request(merchant_id, created_at);
