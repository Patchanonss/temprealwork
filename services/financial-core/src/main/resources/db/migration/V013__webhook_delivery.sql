ALTER TABLE dispute_event ADD COLUMN published_at TIMESTAMPTZ;
ALTER TABLE risk_review_event ADD COLUMN published_at TIMESTAMPTZ;
CREATE INDEX dispute_event_unpublished_idx ON dispute_event(created_at) WHERE published_at IS NULL;
CREATE INDEX risk_event_unpublished_idx ON risk_review_event(created_at) WHERE published_at IS NULL;

CREATE TABLE webhook_subscription (
    id UUID PRIMARY KEY,
    merchant_id VARCHAR(100) NOT NULL REFERENCES merchant_profile(merchant_id),
    name VARCHAR(120) NOT NULL,
    target_url VARCHAR(1000) NOT NULL,
    signing_secret VARCHAR(128) NOT NULL,
    event_types TEXT[] NOT NULL CHECK(cardinality(event_types)>0),
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    disabled_at TIMESTAMPTZ,
    UNIQUE(merchant_id,name),
    CHECK((active AND disabled_at IS NULL) OR (NOT active AND disabled_at IS NOT NULL))
);
CREATE INDEX webhook_subscription_owner_idx ON webhook_subscription(merchant_id,active);

CREATE TABLE notification_event (
    id UUID PRIMARY KEY,
    source VARCHAR(30) NOT NULL CHECK(source IN ('PAYMENT','MOVEMENT','DISPUTE','RISK')),
    merchant_id VARCHAR(100) NOT NULL,
    event_type VARCHAR(60) NOT NULL,
    payload JSONB NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL,
    materialized_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX notification_event_owner_idx ON notification_event(merchant_id,occurred_at,id);

CREATE TABLE webhook_delivery (
    id UUID PRIMARY KEY,
    event_id UUID NOT NULL REFERENCES notification_event(id),
    subscription_id UUID NOT NULL REFERENCES webhook_subscription(id),
    status VARCHAR(20) NOT NULL CHECK(status IN ('QUEUED','IN_FLIGHT','RETRYING','DELIVERED','DEAD','CANCELED')),
    attempt_count INTEGER NOT NULL DEFAULT 0 CHECK(attempt_count>=0),
    cycle_attempts INTEGER NOT NULL DEFAULT 0 CHECK(cycle_attempts>=0 AND cycle_attempts<=attempt_count),
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    lease_token UUID,
    lease_expires_at TIMESTAMPTZ,
    last_status_code INTEGER CHECK(last_status_code BETWEEN 100 AND 599),
    last_error VARCHAR(300),
    delivered_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE(event_id,subscription_id),
    CHECK((status='IN_FLIGHT' AND lease_token IS NOT NULL AND lease_expires_at IS NOT NULL)
        OR (status<>'IN_FLIGHT' AND lease_token IS NULL AND lease_expires_at IS NULL)),
    CHECK((status='DELIVERED' AND delivered_at IS NOT NULL) OR (status<>'DELIVERED' AND delivered_at IS NULL))
);
CREATE INDEX webhook_delivery_due_idx ON webhook_delivery(next_attempt_at,created_at) WHERE status IN ('QUEUED','RETRYING');
CREATE INDEX webhook_delivery_lease_idx ON webhook_delivery(lease_expires_at) WHERE status='IN_FLIGHT';
CREATE INDEX webhook_delivery_subscription_idx ON webhook_delivery(subscription_id,created_at,id);

CREATE TABLE webhook_attempt (
    delivery_id UUID NOT NULL REFERENCES webhook_delivery(id),
    attempt_number INTEGER NOT NULL CHECK(attempt_number>0),
    lease_token UUID NOT NULL UNIQUE,
    started_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at TIMESTAMPTZ,
    outcome VARCHAR(25) CHECK(outcome IN ('DELIVERED','FAILED','LEASE_EXPIRED','CANCELED')),
    status_code INTEGER CHECK(status_code BETWEEN 100 AND 599),
    error VARCHAR(300),
    PRIMARY KEY(delivery_id,attempt_number),
    CHECK((finished_at IS NULL AND outcome IS NULL) OR (finished_at IS NOT NULL AND outcome IS NOT NULL))
);
