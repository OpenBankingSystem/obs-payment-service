-- A batch only groups payments: each keeps its own state, signatures, risk decision and history.
CREATE TABLE payment.payment_batches (
    batch_id UUID PRIMARY KEY DEFAULT uuidv7(),
    client_id UUID NOT NULL,
    name VARCHAR(140) NOT NULL,
    source VARCHAR(16) NOT NULL CHECK (source IN ('MANUAL','IMPORT')),
    created_by UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    request_key VARCHAR(128) NOT NULL,
    fingerprint VARCHAR(64) NOT NULL,
    -- Result of the import that created the batch, returned again when the request is repeated.
    report JSONB,
    UNIQUE (client_id, created_by, request_key)
);
CREATE INDEX payment_batches_client_idx ON payment.payment_batches (client_id, created_at DESC, batch_id DESC);

CREATE TABLE payment.batch_items (
    payment_id UUID PRIMARY KEY,
    batch_id UUID NOT NULL REFERENCES payment.payment_batches (batch_id),
    client_id UUID NOT NULL,
    position INTEGER NOT NULL CHECK (position > 0),
    FOREIGN KEY (payment_id, client_id) REFERENCES payment.payments (payment_id, client_id),
    UNIQUE (batch_id, position)
);
-- Finds a document number that is already in use while a file is imported.
CREATE INDEX payments_document_number_idx ON payment.payments (client_id, (instruction ->> 'documentNumber'));
