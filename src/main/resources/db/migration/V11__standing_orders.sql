-- One signature covers a fixed recipient, a fixed amount and the whole schedule.
CREATE TABLE payment.standing_orders (
    order_id UUID PRIMARY KEY DEFAULT uuidv7(),
    client_id UUID NOT NULL,
    name VARCHAR(140) NOT NULL,
    instruction JSONB NOT NULL CHECK (jsonb_typeof(instruction) = 'object'),
    content_hash VARCHAR(64) NOT NULL CHECK (content_hash ~ '^[0-9a-f]{64}$'),
    state VARCHAR(16) NOT NULL CHECK (state IN ('DRAFT','READY','AUTHORIZED','ACTIVE','PAUSED','COMPLETED','CANCELLED')),
    revision BIGINT NOT NULL DEFAULT 1 CHECK (revision >= 1),
    authorization_reference VARCHAR(255),
    created_by UUID NOT NULL,
    activated_by UUID,
    next_number INTEGER,
    next_date DATE,
    pause_reason VARCHAR(64),
    request_key VARCHAR(128) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    UNIQUE (client_id, created_by, request_key),
    CHECK (state NOT IN ('AUTHORIZED','ACTIVE','PAUSED','COMPLETED') OR authorization_reference IS NOT NULL),
    CHECK (state <> 'ACTIVE' OR (activated_by IS NOT NULL AND next_number IS NOT NULL AND next_date IS NOT NULL))
);
CREATE INDEX standing_orders_client_idx ON payment.standing_orders (client_id, created_at DESC, order_id DESC);
CREATE INDEX standing_orders_due_idx ON payment.standing_orders (next_date) WHERE state = 'ACTIVE';

CREATE TABLE payment.standing_order_runs (
    payment_id UUID PRIMARY KEY REFERENCES payment.payments (payment_id),
    order_id UUID NOT NULL REFERENCES payment.standing_orders (order_id),
    number INTEGER NOT NULL CHECK (number >= 1),
    nominal_date DATE NOT NULL,
    state VARCHAR(16) NOT NULL CHECK (state IN ('PENDING','DONE')),
    next_attempt_at TIMESTAMPTZ NOT NULL,
    last_code VARCHAR(64),
    -- The same scheduled payment can never be created twice.
    UNIQUE (order_id, number)
);
CREATE INDEX standing_order_runs_due_idx ON payment.standing_order_runs (next_attempt_at) WHERE state = 'PENDING';
