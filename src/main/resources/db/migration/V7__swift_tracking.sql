-- UETR identifies one SWIFT payment across all banks. It is assigned before the first bank submission.
ALTER TABLE payment.payments ADD COLUMN uetr UUID;
CREATE UNIQUE INDEX payments_uetr_idx ON payment.payments (uetr) WHERE uetr IS NOT NULL;

-- Append-only steps reported by the banks that handled the payment. They describe the route
-- of the money and never change the payment state, which only bank status events may do.
CREATE TABLE payment.swift_tracking_events (
    tracking_id UUID PRIMARY KEY DEFAULT uuidv7(),
    payment_id UUID NOT NULL,
    client_id UUID NOT NULL,
    event_key VARCHAR(128) NOT NULL,
    fingerprint VARCHAR(64) NOT NULL CHECK (fingerprint ~ '^[0-9a-f]{64}$'),
    uetr UUID NOT NULL,
    status VARCHAR(8) NOT NULL CHECK (status IN ('SENT', 'ACSP', 'PDNG', 'ACCC', 'RJCT', 'RETN')),
    reason_code VARCHAR(8),
    agent_bic VARCHAR(11) NOT NULL,
    next_agent_bic VARCHAR(11),
    amount_minor BIGINT CHECK (amount_minor > 0),
    currency VARCHAR(3),
    fee_minor BIGINT CHECK (fee_minor > 0),
    fee_currency VARCHAR(3),
    reported_at TIMESTAMPTZ NOT NULL,
    recorded_at TIMESTAMPTZ NOT NULL,
    recorded_by VARCHAR(200) NOT NULL,
    UNIQUE (client_id, event_key),
    CHECK ((amount_minor IS NULL) = (currency IS NULL)),
    CHECK ((fee_minor IS NULL) = (fee_currency IS NULL)),
    FOREIGN KEY (payment_id, client_id) REFERENCES payment.payments (payment_id, client_id)
);
CREATE INDEX swift_tracking_events_payment_idx
    ON payment.swift_tracking_events (client_id, payment_id, reported_at DESC, tracking_id DESC);
