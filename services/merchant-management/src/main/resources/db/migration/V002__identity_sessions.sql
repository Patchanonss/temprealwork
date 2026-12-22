CREATE TABLE identity_user (
    id UUID PRIMARY KEY,
    email VARCHAR(254) NOT NULL UNIQUE,
    display_name VARCHAR(120) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE merchant_member (
    id UUID PRIMARY KEY,
    merchant_id VARCHAR(100) NOT NULL REFERENCES merchant_profile(merchant_id),
    user_id UUID NOT NULL REFERENCES identity_user(id),
    role VARCHAR(20) NOT NULL CHECK (role IN ('ADMIN','PAYMENTS','READ_ONLY')),
    status VARCHAR(20) NOT NULL CHECK (status IN ('INVITED','ACTIVE','REVOKED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE(merchant_id, user_id)
);
CREATE INDEX merchant_member_owner_idx ON merchant_member(merchant_id, created_at, id);

CREATE TABLE member_challenge (
    id UUID PRIMARY KEY,
    member_id UUID NOT NULL REFERENCES merchant_member(id),
    token_hash CHAR(64) NOT NULL UNIQUE,
    purpose VARCHAR(20) NOT NULL CHECK (purpose IN ('INVITE','LOGIN')),
    expires_at TIMESTAMPTZ NOT NULL,
    consumed_at TIMESTAMPTZ,
    revoked_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX member_challenge_open_idx ON member_challenge(member_id, purpose) WHERE consumed_at IS NULL AND revoked_at IS NULL;

CREATE TABLE merchant_session (
    id UUID PRIMARY KEY,
    member_id UUID NOT NULL REFERENCES merchant_member(id),
    token_hash CHAR(64) NOT NULL UNIQUE,
    user_agent VARCHAR(200),
    ip_address VARCHAR(80),
    last_seen_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX merchant_session_open_idx ON merchant_session(member_id) WHERE revoked_at IS NULL;

CREATE TABLE member_audit (
    id UUID PRIMARY KEY,
    member_id UUID NOT NULL REFERENCES merchant_member(id),
    action VARCHAR(40) NOT NULL,
    previous_role VARCHAR(20),
    next_role VARCHAR(20),
    actor_id VARCHAR(120) NOT NULL DEFAULT 'system',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX member_audit_history_idx ON member_audit(member_id, created_at, id);
