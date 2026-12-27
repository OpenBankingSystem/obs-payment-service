CREATE SCHEMA IF NOT EXISTS payment;

CREATE TABLE payment.payments (
    payment_id UUID PRIMARY KEY DEFAULT uuidv7(),
    client_id UUID NOT NULL,
    created_by UUID NOT NULL,
    instruction JSONB NOT NULL,
    state VARCHAR(16) NOT NULL CHECK (state IN ('DRAFT','READY','AUTHORIZED','QUEUED','SENDING','IN_BANK','EXECUTED','REJECTED','FAILED','CANCELLED')),
    revision BIGINT NOT NULL DEFAULT 1 CHECK (revision >= 1),
    content_hash VARCHAR(64) NOT NULL CHECK (content_hash ~ '^[0-9a-f]{64}$'),
    authorization_reference VARCHAR(255),
    bank_payment_id VARCHAR(255),
    failure_code VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    UNIQUE (payment_id, client_id),
    CHECK (jsonb_typeof(instruction) = 'object'),
    CHECK (state NOT IN ('AUTHORIZED','QUEUED','SENDING','IN_BANK','EXECUTED','REJECTED','FAILED') OR authorization_reference IS NOT NULL),
    CHECK (state NOT IN ('IN_BANK','EXECUTED','REJECTED') OR bank_payment_id IS NOT NULL)
);
CREATE INDEX payments_client_created_idx ON payment.payments (client_id, created_at DESC, payment_id DESC);
CREATE INDEX payments_client_state_created_idx ON payment.payments (client_id, state, created_at DESC, payment_id DESC);
CREATE UNIQUE INDEX payments_bank_id_idx ON payment.payments (client_id, bank_payment_id) WHERE bank_payment_id IS NOT NULL;

CREATE TABLE payment.payment_history (
    event_id UUID PRIMARY KEY DEFAULT uuidv7(),
    payment_id UUID NOT NULL,
    client_id UUID NOT NULL,
    from_state VARCHAR(16),
    to_state VARCHAR(16) NOT NULL,
    revision BIGINT NOT NULL CHECK (revision >= 1),
    operation VARCHAR(32) NOT NULL,
    caller VARCHAR(512) NOT NULL,
    code VARCHAR(64),
    occurred_at TIMESTAMPTZ NOT NULL,
    FOREIGN KEY (payment_id, client_id) REFERENCES payment.payments (payment_id, client_id)
);
CREATE INDEX payment_history_payment_idx ON payment.payment_history (client_id, payment_id, occurred_at DESC, event_id DESC);

CREATE TABLE payment.idempotency (
    idempotency_id UUID PRIMARY KEY DEFAULT uuidv7(),
    client_id UUID NOT NULL,
    principal VARCHAR(255) NOT NULL,
    request_key VARCHAR(128) NOT NULL,
    fingerprint VARCHAR(64) NOT NULL,
    response JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    UNIQUE (client_id, principal, request_key)
);

CREATE TABLE payment.bank_events (
    event_id UUID PRIMARY KEY DEFAULT uuidv7(),
    client_id UUID NOT NULL,
    event_key VARCHAR(128) NOT NULL,
    fingerprint VARCHAR(64) NOT NULL,
    response JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    UNIQUE (client_id, event_key)
);

CREATE TABLE payment.dispatch_outbox (
    dispatch_id UUID PRIMARY KEY DEFAULT uuidv7(),
    payment_id UUID NOT NULL UNIQUE REFERENCES payment.payments (payment_id),
    state VARCHAR(16) NOT NULL CHECK (state IN ('PENDING','LEASED','DONE')),
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    retry_allowed BOOLEAN NOT NULL DEFAULT FALSE,
    available_at TIMESTAMPTZ NOT NULL,
    lease_token UUID,
    lease_until TIMESTAMPTZ,
    last_code VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CHECK ((state = 'LEASED' AND lease_token IS NOT NULL AND lease_until IS NOT NULL) OR (state <> 'LEASED' AND lease_token IS NULL AND lease_until IS NULL))
);
CREATE INDEX dispatch_outbox_due_idx ON payment.dispatch_outbox (available_at, dispatch_id) WHERE state = 'PENDING';
CREATE INDEX dispatch_outbox_lease_idx ON payment.dispatch_outbox (lease_until) WHERE state = 'LEASED';
