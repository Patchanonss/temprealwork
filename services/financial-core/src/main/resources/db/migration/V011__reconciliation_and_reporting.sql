-- The journal is the common source of posted activity across all three command families.
CREATE VIEW financial_activity AS
SELECT e.id AS journal_id,p.merchant_id,e.currency,p.id AS reference,'CAPTURE'::TEXT AS type,
       p.captured_minor AS amount_minor,0::BIGINT AS fee_minor,e.created_at AS occurred_at,p.id AS payment_id
FROM journal_entry e JOIN payment_command c ON c.id=e.command_id
JOIN payment p ON p.id=c.payment_id WHERE c.operation='CAPTURE' AND c.state='COMPLETED' AND c.provider_outcome='APPROVED'
UNION ALL
SELECT e.id,m.merchant_id,e.currency,m.id,m.type::TEXT,m.amount_minor,m.fee_minor,e.created_at,m.payment_id
FROM journal_entry e JOIN money_movement m ON m.id=e.movement_id WHERE m.status='COMPLETED'
UNION ALL
SELECT e.id,d.merchant_id,e.currency,a.id,a.type::TEXT,d.amount_minor,0::BIGINT,e.created_at,d.payment_id
FROM journal_entry e JOIN dispute_accounting a ON a.id=e.dispute_accounting_id
JOIN dispute_case d ON d.id=a.dispute_id WHERE a.state='POSTED';

CREATE INDEX journal_created_idx ON journal_entry(created_at,id);
CREATE TABLE reconciliation_run (
    id UUID PRIMARY KEY,
    merchant_id VARCHAR(100) NOT NULL REFERENCES merchant_profile(merchant_id),
    provider_reference VARCHAR(150) NOT NULL,
    currency CHAR(3) NOT NULL,
    period_from TIMESTAMPTZ NOT NULL,
    period_to TIMESTAMPTZ NOT NULL,
    fingerprint CHAR(64) NOT NULL,
    status VARCHAR(20) NOT NULL CHECK (status IN ('MATCHED','EXCEPTIONS','RESOLVED')),
    expected_count INTEGER NOT NULL CHECK (expected_count>=0),
    line_count INTEGER NOT NULL CHECK (line_count>=0),
    exception_count INTEGER NOT NULL CHECK (exception_count>=0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE(merchant_id,provider_reference),
    CHECK(period_to>period_from)
);
CREATE INDEX reconciliation_owner_idx ON reconciliation_run(merchant_id,currency,created_at);
CREATE TABLE reconciliation_line (
    id UUID PRIMARY KEY,
    run_id UUID NOT NULL REFERENCES reconciliation_run(id),
    line_id VARCHAR(150) NOT NULL,
    type VARCHAR(20) NOT NULL CHECK(type IN ('CAPTURE','REFUND','PAYOUT','SETTLEMENT','CHARGEBACK','REVERSAL')),
    reference UUID NOT NULL,
    amount_minor BIGINT NOT NULL CHECK(amount_minor>=0),
    fee_minor BIGINT NOT NULL CHECK(fee_minor>=0),
    matched_journal_id UUID REFERENCES journal_entry(id),
    status VARCHAR(20) NOT NULL CHECK(status IN ('MATCHED','EXCEPTION')),
    UNIQUE(run_id,line_id)
);
CREATE TABLE reconciliation_exception (
    id UUID PRIMARY KEY,
    run_id UUID NOT NULL REFERENCES reconciliation_run(id),
    line_id UUID REFERENCES reconciliation_line(id),
    reference UUID NOT NULL,
    activity_type VARCHAR(20) NOT NULL,
    type VARCHAR(30) NOT NULL CHECK(type IN ('UNKNOWN_REFERENCE','DUPLICATE_REFERENCE','AMOUNT_MISMATCH','FEE_MISMATCH','MISSING_PROVIDER')),
    status VARCHAR(20) NOT NULL CHECK(status IN ('OPEN','INVESTIGATING','RESOLVED')),
    expected_minor BIGINT,
    actual_minor BIGINT,
    reason VARCHAR(500),
    resolution_journal_id UUID REFERENCES journal_entry(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX reconciliation_exception_queue_idx ON reconciliation_exception(run_id,status,created_at);
CREATE TABLE reconciliation_exception_event (
    id UUID PRIMARY KEY,
    exception_id UUID NOT NULL REFERENCES reconciliation_exception(id),
    status VARCHAR(20) NOT NULL,
    reason VARCHAR(500) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX reconciliation_history_idx ON reconciliation_exception_event(exception_id,created_at,id);
