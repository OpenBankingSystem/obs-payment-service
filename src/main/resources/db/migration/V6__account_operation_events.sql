-- Statement details reported by the bank. Movements recorded earlier keep NULL.
ALTER TABLE payment.account_operations
    ADD COLUMN booking_date DATE,
    ADD COLUMN value_date DATE,
    ADD COLUMN counterparty_tax_id VARCHAR(20),
    ADD COLUMN document_number VARCHAR(64);

-- One event per posted movement. Movements are immutable, so the event body is built
-- from the referenced row when it is published and is identical on every retry.
CREATE TABLE payment.account_operation_outbox (
    event_id UUID PRIMARY KEY DEFAULT uuidv7(),
    operation_id UUID NOT NULL UNIQUE REFERENCES payment.account_operations (operation_id),
    state VARCHAR(12) NOT NULL CHECK (state IN ('PENDING', 'LEASED', 'PUBLISHED')),
    attempts INTEGER NOT NULL CHECK (attempts >= 0),
    available_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    lease_token UUID,
    lease_until TIMESTAMPTZ,
    published_at TIMESTAMPTZ,
    CHECK ((state = 'LEASED') = (lease_token IS NOT NULL AND lease_until IS NOT NULL)),
    CHECK ((state = 'PUBLISHED') = (published_at IS NOT NULL))
);
CREATE INDEX account_operation_outbox_due_idx
    ON payment.account_operation_outbox (available_at, event_id) WHERE state <> 'PUBLISHED';

-- Movements recorded before events existed are published once as well.
INSERT INTO payment.account_operation_outbox (operation_id, state, attempts, available_at, created_at)
SELECT operation_id, 'PENDING', 0, now(), now() FROM payment.account_operations ORDER BY recorded_at, operation_id;
