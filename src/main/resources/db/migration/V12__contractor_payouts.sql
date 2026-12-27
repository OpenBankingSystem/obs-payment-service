-- Sole proprietors the company pays under a contract. Requisites are copied into every payment.
CREATE TABLE payment.contractors (
    contractor_id UUID PRIMARY KEY DEFAULT uuidv7(),
    client_id UUID NOT NULL,
    tax_id VARCHAR(10) NOT NULL,
    contract_number VARCHAR(50) NOT NULL,
    details JSONB NOT NULL CHECK (jsonb_typeof(details) = 'object'),
    search_text TEXT NOT NULL,
    revision BIGINT NOT NULL DEFAULT 1 CHECK (revision >= 1),
    created_by UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    updated_by UUID NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    requisites_changed_by UUID,
    requisites_changed_at TIMESTAMPTZ,
    deleted_at TIMESTAMPTZ,
    UNIQUE (contractor_id, client_id),
    CHECK ((requisites_changed_by IS NULL) = (requisites_changed_at IS NULL))
);
CREATE UNIQUE INDEX contractors_contract_idx ON payment.contractors (client_id, tax_id, contract_number) WHERE deleted_at IS NULL;
CREATE INDEX contractors_client_idx ON payment.contractors (client_id, contractor_id DESC) WHERE deleted_at IS NULL;

CREATE TABLE payment.contractor_history (
    event_id UUID PRIMARY KEY DEFAULT uuidv7(),
    contractor_id UUID NOT NULL REFERENCES payment.contractors (contractor_id),
    revision BIGINT NOT NULL,
    operation VARCHAR(16) NOT NULL CHECK (operation IN ('CREATE','UPDATE','DELETE')),
    user_id UUID NOT NULL,
    details JSONB NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX contractor_history_idx ON payment.contractor_history (contractor_id, event_id DESC);

ALTER TABLE payment.payment_batches DROP CONSTRAINT payment_batches_source_check;
ALTER TABLE payment.payment_batches ADD CONSTRAINT payment_batches_source_check CHECK (source IN ('MANUAL','IMPORT','PAYOUT'));

-- What each payment of a payout batch settles. State, signatures and the risk decision stay with the payment.
CREATE TABLE payment.payout_items (
    payment_id UUID PRIMARY KEY REFERENCES payment.batch_items (payment_id),
    batch_id UUID NOT NULL REFERENCES payment.payment_batches (batch_id),
    client_id UUID NOT NULL,
    position INTEGER NOT NULL CHECK (position > 0),
    contractor_id UUID NOT NULL,
    contractor_name VARCHAR(140) NOT NULL,
    act_number VARCHAR(50) NOT NULL,
    act_date DATE NOT NULL,
    -- The rejected or cancelled payment this one is made instead of.
    replaces_payment_id UUID UNIQUE REFERENCES payment.payout_items (payment_id),
    FOREIGN KEY (contractor_id, client_id) REFERENCES payment.contractors (contractor_id, client_id),
    UNIQUE (batch_id, position)
);
CREATE INDEX payout_items_act_idx ON payment.payout_items (contractor_id, act_number, act_date);
