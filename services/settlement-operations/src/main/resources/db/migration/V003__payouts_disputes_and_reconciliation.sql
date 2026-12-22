CREATE TABLE payout_policy (
    merchant_id VARCHAR(100) NOT NULL,
    currency CHAR(3) NOT NULL,
    auto_approve_threshold_minor BIGINT NOT NULL CHECK (auto_approve_threshold_minor >= 0),
    four_eyes_threshold_minor BIGINT NOT NULL CHECK (four_eyes_threshold_minor >= auto_approve_threshold_minor),
    updated_by VARCHAR(120) NOT NULL DEFAULT 'system',
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (merchant_id, currency)
);

CREATE TABLE governed_payout (
    id UUID PRIMARY KEY,
    merchant_id VARCHAR(100) NOT NULL,
    idempotency_key VARCHAR(200) NOT NULL,
    beneficiary_ref VARCHAR(150) NOT NULL,
    currency CHAR(3) NOT NULL,
    amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
    status VARCHAR(25) NOT NULL CHECK (status IN ('PENDING_APPROVAL','APPROVED','REJECTED','EXECUTED')),
    requires_four_eyes BOOLEAN NOT NULL DEFAULT FALSE,
    auto_approved BOOLEAN NOT NULL DEFAULT FALSE,
    requested_by VARCHAR(120) NOT NULL,
    approved_by VARCHAR(120),
    rejected_by VARCHAR(120),
    decision_reason VARCHAR(500),
    journal_entry_id UUID REFERENCES settlement_journal_entry(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    decided_at TIMESTAMPTZ,
    executed_at TIMESTAMPTZ,
    UNIQUE (merchant_id, idempotency_key),
    CHECK (NOT requires_four_eyes OR approved_by IS NULL OR approved_by <> requested_by)
);
CREATE INDEX governed_payout_merchant_idx ON governed_payout(merchant_id, created_at DESC);

CREATE TABLE payout_audit (
    id UUID PRIMARY KEY,
    payout_id UUID NOT NULL REFERENCES governed_payout(id),
    action VARCHAR(30) NOT NULL,
    previous_status VARCHAR(25),
    next_status VARCHAR(25) NOT NULL,
    actor_id VARCHAR(120) NOT NULL,
    reason VARCHAR(500),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX payout_audit_idx ON payout_audit(payout_id, created_at, id);

CREATE TABLE dispute_case (
    id UUID PRIMARY KEY,
    merchant_id VARCHAR(100) NOT NULL,
    payment_id UUID NOT NULL,
    provider_reference VARCHAR(150) NOT NULL,
    currency CHAR(3) NOT NULL,
    amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
    reason VARCHAR(120) NOT NULL,
    status VARCHAR(25) NOT NULL CHECK (status IN ('OPEN','EVIDENCE_SUBMITTED','REPRESENTED','WON','LOST')),
    deadline TIMESTAMPTZ NOT NULL,
    journal_entry_id UUID REFERENCES settlement_journal_entry(id),
    reversal_journal_id UUID REFERENCES settlement_journal_entry(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (merchant_id, provider_reference)
);
CREATE INDEX dispute_deadline_idx ON dispute_case(status, deadline);

CREATE TABLE dispute_checklist_item (
    case_id UUID NOT NULL REFERENCES dispute_case(id),
    item_key VARCHAR(60) NOT NULL,
    label VARCHAR(200) NOT NULL,
    required BOOLEAN NOT NULL DEFAULT TRUE,
    submitted BOOLEAN NOT NULL DEFAULT FALSE,
    evidence_ref VARCHAR(200),
    submitted_by VARCHAR(120),
    submitted_at TIMESTAMPTZ,
    PRIMARY KEY (case_id, item_key)
);

CREATE TABLE recon_exception_detail (
    id UUID PRIMARY KEY,
    merchant_id VARCHAR(100) NOT NULL,
    run_reference VARCHAR(150) NOT NULL,
    payment_reference VARCHAR(150) NOT NULL,
    exception_type VARCHAR(40) NOT NULL CHECK (exception_type IN (
        'AMOUNT_MISMATCH','FEE_MISMATCH','MISSING_INTERNAL','MISSING_PROVIDER','DUPLICATE_REFERENCE'
    )),
    currency CHAR(3) NOT NULL,
    expected_amount_minor BIGINT NOT NULL DEFAULT 0 CHECK (expected_amount_minor >= 0),
    actual_amount_minor BIGINT NOT NULL DEFAULT 0 CHECK (actual_amount_minor >= 0),
    expected_fee_minor BIGINT NOT NULL DEFAULT 0 CHECK (expected_fee_minor >= 0),
    actual_fee_minor BIGINT NOT NULL DEFAULT 0 CHECK (actual_fee_minor >= 0),
    fee_delta_minor BIGINT GENERATED ALWAYS AS (actual_fee_minor - expected_fee_minor) STORED,
    status VARCHAR(20) NOT NULL CHECK (status IN ('OPEN','ADJUSTMENT_PENDING','RESOLVED')),
    adjustment_journal_id UUID REFERENCES settlement_journal_entry(id),
    notes VARCHAR(500),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    resolved_at TIMESTAMPTZ
);
CREATE INDEX recon_exception_merchant_idx ON recon_exception_detail(merchant_id, status, created_at DESC);

CREATE TABLE adjustment_journal (
    id UUID PRIMARY KEY,
    merchant_id VARCHAR(100) NOT NULL,
    exception_id UUID REFERENCES recon_exception_detail(id),
    currency CHAR(3) NOT NULL,
    debit_account VARCHAR(180) NOT NULL,
    credit_account VARCHAR(180) NOT NULL,
    amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
    reason VARCHAR(500) NOT NULL,
    status VARCHAR(20) NOT NULL CHECK (status IN ('PENDING','APPROVED','REJECTED')),
    requested_by VARCHAR(120) NOT NULL,
    decided_by VARCHAR(120),
    decision_reason VARCHAR(500),
    journal_entry_id UUID REFERENCES settlement_journal_entry(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    decided_at TIMESTAMPTZ,
    CHECK (decided_by IS NULL OR decided_by <> requested_by),
    CHECK ((status = 'PENDING' AND decided_at IS NULL AND decided_by IS NULL)
        OR (status <> 'PENDING' AND decided_at IS NOT NULL)),
    CHECK (debit_account <> credit_account)
);
CREATE INDEX adjustment_journal_merchant_idx ON adjustment_journal(merchant_id, status, created_at DESC);
