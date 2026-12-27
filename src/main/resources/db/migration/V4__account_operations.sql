-- Only bank-posted movements enter this ledger. Creating or executing an
-- instruction does not synthesize an operation or update an account balance.
CREATE TABLE payment.account_operations (
    operation_id UUID PRIMARY KEY DEFAULT uuidv7(),
    client_id UUID NOT NULL,
    account_id UUID NOT NULL,
    bank_operation_id VARCHAR(255) NOT NULL,
    direction VARCHAR(8) NOT NULL CHECK (direction IN ('INCOMING', 'OUTGOING')),
    amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
    currency VARCHAR(3) NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    occurred_at TIMESTAMPTZ NOT NULL,
    counterparty_iban VARCHAR(34),
    counterparty_name VARCHAR(255),
    purpose VARCHAR(2048),
    payment_id UUID,
    fingerprint VARCHAR(64) NOT NULL CHECK (fingerprint ~ '^[0-9a-f]{64}$'),
    recorded_at TIMESTAMPTZ NOT NULL,
    recorded_by VARCHAR(200) NOT NULL,
    UNIQUE (client_id, account_id, bank_operation_id),
    FOREIGN KEY (payment_id, client_id) REFERENCES payment.payments (payment_id, client_id)
);
CREATE INDEX account_operations_account_time_idx
    ON payment.account_operations (client_id, account_id, currency, occurred_at DESC, operation_id DESC);
CREATE INDEX account_operations_account_direction_time_idx
    ON payment.account_operations (client_id, account_id, currency, direction, occurred_at DESC, operation_id DESC);
